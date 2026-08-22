package com.ajanuary.watson.programme;

import com.ajanuary.watson.config.Config;
import com.ajanuary.watson.db.DatabaseManager;
import com.ajanuary.watson.notification.EventDispatcher;
import com.ajanuary.watson.notification.ReadyEvent;
import java.sql.SQLException;
import java.util.HashSet;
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
 * programme threads, so this un-archives them again: immediately via a live event listener, plus
 * a reconciliation sweep at startup and periodically, since a dropped gateway connection can
 * cause the live listener to miss an archive event.
 */
public class ThreadArchiveGuard implements EventListener {

  private static final long SWEEP_INTERVAL_MINUTES = 60;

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
            this::sweep, SWEEP_INTERVAL_MINUTES, SWEEP_INTERVAL_MINUTES, TimeUnit.MINUTES);
  }

  @Override
  public void onEvent(@NotNull GenericEvent event) {
    if (!(event instanceof ChannelUpdateArchivedEvent archivedEvent)) {
      return;
    }
    if (!Boolean.TRUE.equals(archivedEvent.getNewValue())) {
      return;
    }
    if (archivedEvent.getGuild() == null
        || !archivedEvent.getGuild().getId().equals(config.guildId())) {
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
