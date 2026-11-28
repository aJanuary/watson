package com.ajanuary.watson.programme;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

/**
 * Parses ConClár {@code schemaVersion: 2} programme JSON.
 *
 * @see <a href="https://github.com/lostcarpark/conclar/blob/main/docs/conclar_file_specs.md">
 *     ConClár file specs</a>
 */
public class ConclarParser {

  private static final String MODERATOR_SUFFIX = "(moderator)";

  private final ObjectMapper objectMapper =
      JsonMapper.builder().enable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION).build();

  public List<ProgrammeItem> parse(String json) throws IOException {
    var root = objectMapper.readTree(json);
    if (!root.isObject() || root.path("schemaVersion").asInt() != 2) {
      throw new IOException("Unsupported ConClár schemaVersion: " + root.get("schemaVersion"));
    }
    var schedule = root.get("schedule");
    var people = root.get("people");
    if (schedule == null || !schedule.isArray()) {
      throw new IOException("Programme JSON has no schedule array");
    }

    var peopleNames = parsePeopleNames(people);
    var tagLabels = collectTagLabels(schedule);
    var items = new ArrayList<ProgrammeItem>();
    for (var item : schedule) {
      items.add(parseItem(item, peopleNames, tagLabels));
    }
    return items;
  }

  private static Map<String, String> parsePeopleNames(JsonNode people) {
    var names = new HashMap<String, String>();
    if (people == null || !people.isArray()) {
      return names;
    }
    for (var person : people) {
      var id = text(person.get("id"));
      var name = formatPersonName(person.get("name"));
      if (id != null && name != null) {
        names.put(id, name);
      }
    }
    return names;
  }

  private static String formatPersonName(JsonNode name) {
    if (name == null || name.isNull()) {
      return null;
    }
    if (!name.isArray()) {
      return name.asText();
    }
    // [ "First", "Last", "Prefix", "Suffix" ] or [ "Full Name" ]
    var first = name.path(0).asText("");
    var last = name.path(1).asText("");
    var prefix = name.path(2).asText("");
    var suffix = name.path(3).asText("");
    var formatted =
        String.join(" ", List.of(prefix, first, last, suffix).stream().filter(s -> !s.isBlank()).toList());
    return formatted.isEmpty() ? null : formatted;
  }

  // Object-form tags only need their label given once; later references can carry just the value.
  private static Map<String, String> collectTagLabels(JsonNode schedule) {
    var labels = new HashMap<String, String>();
    for (var item : schedule) {
      var tags = item.get("tags");
      if (tags == null || !tags.isArray()) {
        continue;
      }
      for (var tag : tags) {
        if (tag.isObject() && tag.hasNonNull("value") && tag.hasNonNull("label")) {
          labels.putIfAbsent(tag.get("value").asText(), tag.get("label").asText());
        }
      }
    }
    return labels;
  }

  private static ProgrammeItem parseItem(
      JsonNode item, Map<String, String> peopleNames, Map<String, String> tagLabels)
      throws IOException {
    var id = text(item.get("id"));
    LocalDate date = null;
    LocalTime time = null;
    ZonedDateTime dateTime = null;
    var dateTimeText = text(item.get("datetime"));
    try {
      if (dateTimeText != null) {
        try {
          dateTime = OffsetDateTime.parse(dateTimeText).toZonedDateTime();
        } catch (DateTimeParseException e) {
          // No offset: the time is in the event's timezone
          var localDateTime = LocalDateTime.parse(dateTimeText);
          date = localDateTime.toLocalDate();
          time = localDateTime.toLocalTime();
        }
      } else {
        date = LocalDate.parse(item.path("date").asText());
        time = LocalTime.parse(item.path("time").asText());
      }
    } catch (DateTimeParseException e) {
      throw new IOException("Programme item " + id + " has an invalid start time", e);
    }

    return new ProgrammeItem(
        id,
        text(item.get("title")),
        parseTags(item.get("tags"), tagLabels),
        date,
        time,
        dateTime,
        item.path("mins").asInt(0),
        parseLoc(item.get("loc")),
        parsePeople(item.get("people"), peopleNames),
        text(item.get("desc")),
        parseLinks(item.get("links")));
  }

  private static List<String> parseTags(JsonNode tags, Map<String, String> tagLabels) {
    if (tags == null || !tags.isArray()) {
      return List.of();
    }
    var result = new ArrayList<String>();
    for (var tag : tags) {
      if (tag.isTextual()) {
        result.add(tag.asText());
      } else if (tag.hasNonNull("label")) {
        result.add(tag.get("label").asText());
      } else if (tag.hasNonNull("value")) {
        var value = tag.get("value").asText();
        result.add(tagLabels.getOrDefault(value, value));
      }
    }
    return result;
  }

  private static String parseLoc(JsonNode loc) {
    if (loc == null || loc.isNull()) {
      return null;
    }
    if (loc.isArray()) {
      return loc.isEmpty() ? null : text(loc.get(0));
    }
    return loc.asText();
  }

  private static List<String> parsePeople(JsonNode people, Map<String, String> peopleNames) {
    if (people == null || !people.isArray()) {
      return List.of();
    }
    var names = new ArrayList<String>();
    for (var person : people) {
      var name = person.hasNonNull("name") ? person.get("name").asText() : peopleNames.get(text(person.get("id")));
      if (name == null) {
        continue;
      }
      var isModerator = person.path("role").asText("").equalsIgnoreCase("moderator");
      if (isModerator && !name.endsWith(MODERATOR_SUFFIX)) {
        name = name + " " + MODERATOR_SUFFIX;
      }
      names.add(name);
    }
    return names.stream()
        .sorted(
            (a, b) -> {
              var aMod = a.endsWith(MODERATOR_SUFFIX);
              var bMod = b.endsWith(MODERATOR_SUFFIX);
              if (aMod != bMod) {
                return aMod ? -1 : 1;
              }
              return a.compareTo(b);
            })
        .toList();
  }

  private static Map<String, String> parseLinks(JsonNode links) {
    // Empty links are sometimes serialised as [] rather than {}
    if (links == null || !links.isObject()) {
      return Map.of();
    }
    return StreamSupport.stream(
            ((Iterable<Map.Entry<String, JsonNode>>) links::fields).spliterator(), false)
        .filter(e -> e.getValue().isTextual())
        .collect(
            Collectors.toMap(
                Map.Entry::getKey, e -> e.getValue().asText(), (a, b) -> a, LinkedHashMap::new));
  }

  private static String text(JsonNode node) {
    return node == null || node.isNull() ? null : node.asText();
  }
}
