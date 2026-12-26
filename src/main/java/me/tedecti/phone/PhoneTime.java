package me.tedecti.phone;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Dates and times on the screens. */
class PhoneTime {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter SHORT_DATE = DateTimeFormatter.ofPattern("dd.MM");
    private static final DateTimeFormatter FULL = DateTimeFormatter.ofPattern("dd.MM.yyyy, HH:mm");
    private static final DateTimeFormatter LONG = DateTimeFormatter.ofPattern("d MMMM, HH:mm", Locale.of("ru"));

    private volatile ZoneId zone = ZoneId.systemDefault();

    void setZone(ZoneId zone) {
        this.zone = zone;
    }

    /** The time if it was today, the date otherwise. */
    String shortTime(long millis) {
        ZonedDateTime at = Instant.ofEpochMilli(millis).atZone(zone);
        return (at.toLocalDate().equals(LocalDate.now(zone)) ? TIME : SHORT_DATE).format(at);
    }

    /** Above a message: with the day, unless it was today. */
    String messageTime(long millis) {
        return Instant.ofEpochMilli(millis).atZone(zone).toLocalDate().equals(LocalDate.now(zone)) ? shortTime(millis) : longTime(millis);
    }

    /** When today began. */
    long startOfDay() {
        return LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli();
    }

    /** With the year, for papers. */
    String fullTime(long millis) {
        return FULL.format(Instant.ofEpochMilli(millis).atZone(zone));
    }

    String longTime(long millis) {
        return LONG.format(Instant.ofEpochMilli(millis).atZone(zone));
    }
}
