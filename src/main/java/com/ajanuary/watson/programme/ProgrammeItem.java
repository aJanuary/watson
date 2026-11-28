package com.ajanuary.watson.programme;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

public record ProgrammeItem(
    String id,
    String title,
    List<String> tags,
    LocalDate date,
    LocalTime time,
    ZonedDateTime dateTime,
    int mins,
    String loc,
    List<String> people,
    String desc,
    Map<String, String> links) {

  public ZonedDateTime startTime(ZoneId zoneId) {
    if (dateTime != null) {
      return dateTime.withZoneSameInstant(zoneId);
    } else {
      return ZonedDateTime.of(date, time, zoneId);
    }
  }

  public ZonedDateTime endTime(ZoneId zoneId) {
    return startTime(zoneId).plus(Duration.ofMinutes(mins));
  }
}
