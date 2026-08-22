package com.ajanuary.watson.programme;

import com.ajanuary.watson.config.Config;
import com.ajanuary.watson.db.DatabaseManager;
import com.ajanuary.watson.notification.EventDispatcher;
import com.ajanuary.watson.notification.ReadyEvent;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel;
import net.dv8tion.jda.api.events.GenericEvent;
import net.dv8tion.jda.api.events.channel.update.ChannelUpdateArchivedEvent;
import net.dv8tion.jda.api.hooks.EventListener;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Discord auto-archives forum threads after a week of inactivity. We don't want that for
 * programme threads, so this prevents it from happening in the first place: every known
 * programme thread periodically has its {@code auto_archive_duration} toggled away from and back
 * to {@link #KEEPALIVE_DURATION}, which Discord treats as activity and resets the thread's
 * inactivity clock.
 *
 * <p>Rather than doing this for every thread at once, which would burst hundreds of API calls in
 * one go, threads are split into {@link #ROTATION_BUCKET_COUNT} buckets by hashing their id, and
 * each hourly run only processes the bucket whose turn it is - so every thread still gets reset
 * at least once every {@link #ROTATION_BUCKET_COUNT} hours (well inside the week-long danger
 * window), but each run only touches a small, roughly even slice of threads. The bucket is
 * derived from wall-clock time rather than an in-memory counter, so a restart doesn't skip or
 * repeat buckets.
 *
 * <p>That's the primary defence, but a thread only gets reset roughly every couple of days, so as
 * a fallback this also un-archives threads that slip through anyway: immediately via a live event
 * listener, plus a reconciliation sweep at startup and periodically, since a dropped gateway
 * connection can cause the live listener to miss an archive event.
 */
public class ThreadArchiveGuard implements EventListener {

  private static final long GUARD_INTERVAL_MINUTES = 60;
  private static final int ROTATION_BUCKET_COUNT = 48;
  private static final ThreadChannel.AutoArchiveDuration KEEPALIVE_DURATION =
      ThreadChannel.AutoArchiveDuration.TIME_1_WEEK;
  private static final ThreadChannel.AutoArchiveDuration TOGGLE_DURATION =
      ThreadChannel.AutoArchiveDuration.TIME_3_DAYS;

  private final Logger logger = LoggerFactory.getLogger(ThreadArchiveGuard.class);

  private final JDA jda;
  private final Config config;
  private final DatabaseManager databaseManager;
  private final ProgrammeConfig programmeConfig;

  public ThreadArchiveGuard(
      JDA jda,
      Config config,
      DatabaseManager databaseManager,
      ProgrammeConfig programmeConfig,
      EventDispatcher eventDispatcher) {
    this.jda = jda;
    this.config = config;
    this.databaseManager = databaseManager;
    this.programmeConfig = programmeConfig;

    jda.addEventListener(this);
    eventDispatcher.register(ReadyEvent.class, e -> sweep());

    Executors.newSingleThreadScheduledExecutor()
        .scheduleWithFixedDelay(
            this::runPeriodicGuard, GUARD_INTERVAL_MINUTES, GUARD_INTERVAL_MINUTES, TimeUnit.MINUTES);
  }

  private void runPeriodicGuard() {
    sweep();
    resetArchiveTimers();
  }

  @Override
  public void onEvent(@NotNull GenericEvent event) {
    if (!(event instanceof ChannelUpdateArchivedEvent archivedEvent)) {
      return;
    }
    if (!Boolean.TRUE.equals(archivedEvent.getNewValue())) {
      return;
    }
    if (!archivedEvent.getGuild().getId().equals(config.guildId())) {
      return;
    }
    if (!archivedEvent.getChannelType().isThread()) {
      return;
    }

    var threadChannel = archivedEvent.getChannel().asThreadChannel();

    boolean isOurs;
    try (var conn = databaseManager.getConnection()) {
      isOurs = conn.discordThreadIdExists(threadChannel.getId());
    } catch (SQLException e) {
      logger.error("Failed to check if thread {} is a programme thread", threadChannel.getId(), e);
      return;
    }
    if (!isOurs) {
      return;
    }

    unarchive(threadChannel);
  }

  private void unarchive(ThreadChannel threadChannel) {
    threadChannel
        .getManager()
        .setArchived(false)
        .queue(
            success -> logger.debug("Unarchived thread {}", threadChannel.getId()),
            error -> logger.error("Failed to unarchive thread {}", threadChannel.getId(), error));
  }

  private void resetArchiveTimers() {
    List<String> threadIds;
    try (var conn = databaseManager.getConnection()) {
      threadIds = conn.getAllDiscordThreadIds();
    } catch (SQLException e) {
      logger.error("Failed to load programme thread ids for archive timer reset", e);
      return;
    }

    var currentBucket = currentRotationBucket();
    var processedCount = 0;
    for (var threadId : threadIds) {
      if (rotationBucketFor(threadId) != currentBucket) {
        continue;
      }
      resetArchiveTimer(threadId);
      processedCount++;
    }

    logger.info(
        "Reset archive timers for {} of {} programme threads (rotation bucket {}/{})",
        processedCount,
        threadIds.size(),
        currentBucket,
        ROTATION_BUCKET_COUNT);
  }

  private static int currentRotationBucket() {
    var epochHour = Instant.now().getEpochSecond() / 3600;
    return (int) Math.floorMod(epochHour, ROTATION_BUCKET_COUNT);
  }

  private static int rotationBucketFor(String threadId) {
    return Math.floorMod(threadId.hashCode(), ROTATION_BUCKET_COUNT);
  }

  private void resetArchiveTimer(String threadId) {
    var threadChannel = jda.getThreadChannelById(threadId);
    if (threadChannel == null || threadChannel.isArchived()) {
      // Not resolvable, or already archived: the reactive guard/sweep will deal with it.
      return;
    }

    threadChannel
        .getManager()
        .setAutoArchiveDuration(TOGGLE_DURATION)
        .queue(
            success ->
                threadChannel
                    .getManager()
                    .setAutoArchiveDuration(KEEPALIVE_DURATION)
                    .queue(
                        success2 -> logger.debug("Reset archive timer for thread {}", threadId),
                        error ->
                            logger.error(
                                "Failed to restore archive duration for thread {}",
                                threadId,
                                error)),
            error -> logger.error("Failed to toggle archive duration for thread {}", threadId, error));
  }

  private void sweep() {
    var guild = jda.getGuildById(config.guildId());
    if (guild == null) {
      logger.error(
          "Could not find guild with ID {} while sweeping for archived programme threads",
          config.guildId());
      return;
    }

    HashSet<String> knownThreadIds;
    try (var conn = databaseManager.getConnection()) {
      knownThreadIds = new HashSet<>(conn.getAllDiscordThreadIds());
    } catch (SQLException e) {
      logger.error("Failed to load programme thread ids for archive sweep", e);
      return;
    }

    var checkedCount = new AtomicInteger(0);
    var unarchivedCount = new AtomicInteger(0);

    for (var channelName : programmeConfig.channelNameResolver().getChannelNames()) {
      try {
        for (var forumChannel : guild.getForumChannelsByName(channelName, true)) {
          forumChannel
              .retrieveArchivedPublicThreadChannels()
              .forEachRemaining(
                  thread -> {
                    if (knownThreadIds.contains(thread.getId())) {
                      checkedCount.incrementAndGet();
                      unarchivedCount.incrementAndGet();
                      unarchive(thread);
                    }
                    return true;
                  });
        }
      } catch (Exception e) {
        logger.error("Failed to sweep archived threads for channel '{}'", channelName, e);
      }
    }

    logger.info(
        "Programme thread archive sweep complete: unarchived {} of {} known archived threads",
        unarchivedCount.get(),
        checkedCount.get());
  }
}
