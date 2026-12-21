package com.trainalarm.app.planning

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** London wall-clock helpers shared by the matcher, the planner UI and the demo planner. */
object LondonTime {
    val zone: ZoneId = ZoneId.of("Europe/London")

    fun dayOf(instant: Instant): LocalDate = instant.atZone(zone).toLocalDate()
    fun sameDay(a: Instant, b: Instant) = dayOf(a) == dayOf(b)

    /** A London wall-clock time as an instant; `atZone` moves a gap time forward and takes the first of an overlap, as on iOS. */
    fun instant(year: Int, month: Int, day: Int, hour: Int, minute: Int): Instant =
        LocalDateTime.of(year, month, day, hour, minute).atZone(zone).toInstant()

    /** The date picker's UTC-midnight millis plus a time picker's hour and minute, read as London wall-clock time. */
    fun pickerInstant(dateMillisUtc: Long, hour: Int, minute: Int): Instant {
        val date = Instant.ofEpochMilli(dateMillisUtc).atZone(java.time.ZoneOffset.UTC).toLocalDate()
        return LocalDateTime.of(date, java.time.LocalTime.of(hour, minute)).atZone(zone).toInstant()
    }

    /** Whether the picker's UTC-midnight day is today (London) or up to `PlanConfig.MAX_DAYS_AHEAD` days after it. */
    fun isSelectablePickerDay(dateMillisUtc: Long, today: LocalDate): Boolean {
        val day = Instant.ofEpochMilli(dateMillisUtc).atZone(java.time.ZoneOffset.UTC).toLocalDate()
        return !day.isBefore(today) && !day.isAfter(today.plusDays(PlanConfig.MAX_DAYS_AHEAD.toLong()))
    }
}
