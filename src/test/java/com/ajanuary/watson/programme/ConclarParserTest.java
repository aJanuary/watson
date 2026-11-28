package com.ajanuary.watson.programme;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ConclarParserTest {

  private static final ZoneId LISBON = ZoneId.of("Europe/Lisbon");

  private final ConclarParser parser = new ConclarParser();

  @Test
  void parsesSchemaVersion2() throws IOException {
    var json =
        """
        {
          "schemaVersion": 2,
          "info": { "publishedAt": "2026-11-27T10:15:17+00:00" },
          "schedule": [
            {
              "id": "2",
              "title": "From Convention to Community",
              "tags": [
                { "value": "Track:Online", "category": "Track", "label": "Online" },
                { "value": "Type:Panel", "category": "Type", "label": "Panel" }
              ],
              "datetime": "2026-12-04T18:00:00+00:00",
              "mins": "60",
              "loc": [ "Ruby", "Some Area" ],
              "people": [
                { "id": "0097" },
                { "id": "0124", "role": "moderator" },
                { "id": "0001" }
              ],
              "desc": "<p>Description</p>",
              "links": {
                "meeting": "https://example.com/meeting",
                "streaming": "https://example.com/replay"
              }
            },
            {
              "id": "3",
              "title": "Second",
              "tags": [ { "value": "Type:Panel" } ],
              "datetime": "2026-12-05T10:30:00",
              "mins": "45",
              "loc": [ "Zoom 1" ],
              "people": [],
              "desc": "",
              "links": []
            }
          ],
          "people": [
            { "id": "0001", "name": [ "Meg MacDonald" ], "sortname": "MacDonald Meg" },
            { "id": "0097", "name": [ "Galahad", "", "Sir" ] },
            { "id": "0124", "name": [ "Just", "Someguy", "", "Jr." ] }
          ]
        }
        """;

    var items = parser.parse(json);

    assertEquals(2, items.size());
    var first = items.get(0);
    assertEquals("2", first.id());
    assertEquals("From Convention to Community", first.title());
    assertEquals(List.of("Online", "Panel"), first.tags());
    assertEquals(
        ZonedDateTime.parse("2026-12-04T18:00:00Z").toInstant(), first.startTime(LISBON).toInstant());
    assertEquals(60, first.mins());
    assertEquals("Ruby", first.loc());
    assertEquals(
        List.of("Just Someguy Jr. (moderator)", "Meg MacDonald", "Sir Galahad"), first.people());
    assertEquals("<p>Description</p>", first.desc());
    assertEquals(
        Map.of("meeting", "https://example.com/meeting", "streaming", "https://example.com/replay"),
        first.links());

    var second = items.get(1);
    assertEquals(List.of("Panel"), second.tags());
    assertEquals(
        ZonedDateTime.of(2026, 12, 5, 10, 30, 0, 0, LISBON), second.startTime(LISBON));
    assertEquals(45, second.mins());
    assertEquals(List.of(), second.people());
    assertEquals(Map.of(), second.links());
  }

  @Test
  void rejectsUnknownSchemaVersion() {
    assertThrows(IOException.class, () -> parser.parse("{\"schemaVersion\": 3, \"schedule\": []}"));
  }

  @Test
  void rejectsUnversionedFormat() {
    assertThrows(IOException.class, () -> parser.parse("[]"));
    assertThrows(IOException.class, () -> parser.parse("{\"program\": []}"));
  }

  @Test
  void parsesKonOpasStyleItemFields() throws IOException {
    var json =
        """
        {
          "schemaVersion": 2,
          "schedule": [
            {
              "id": "1",
              "title": "Item",
              "tags": [ "Track:Literature" ],
              "date": "2025-04-18",
              "time": "14:30",
              "mins": "90",
              "loc": [ "Room B" ],
              "people": [ { "id": "p2", "name": "Zed" }, { "id": "p1", "name": "Amy (moderator)" } ]
            }
          ]
        }
        """;

    var item = parser.parse(json).get(0);

    assertEquals(List.of("Track:Literature"), item.tags());
    assertEquals(ZonedDateTime.of(2025, 4, 18, 14, 30, 0, 0, LISBON), item.startTime(LISBON));
    assertEquals(90, item.mins());
    assertEquals(List.of("Amy (moderator)", "Zed"), item.people());
    assertEquals(Map.of(), item.links());
  }
}
