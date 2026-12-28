package com.bslab.dshmuscle.data

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/** Shows timestamps reported by the computer in this phone's own time zone. */
object HostTime {
    private val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    private val WEEKDAYS = arrayOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

    /** Parses ISO-8601 with `Z`/offset; a stamp without zone is taken as local time. */
    fun parse(raw: String?, zone: ZoneId = ZoneId.systemDefault()): ZonedDateTime? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching { Instant.parse(text).atZone(zone) }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(text).atZoneSameInstant(zone) }.getOrNull()
            ?: runCatching { LocalDateTime.parse(text.replace(' ', 'T')).atZone(zone) }.getOrNull()
    }

    /** "今天 17:30", "明天 09:00", "周四 09:00" within a week, otherwise "1月8日 09:00". */
    fun friendly(at: ZonedDateTime, today: LocalDate = LocalDate.now(at.zone)): String {
        val clock = at.format(CLOCK)
        val day = at.toLocalDate()
        return when (val diff = ChronoUnit.DAYS.between(today, day)) {
            -1L -> "昨天 $clock"
            0L -> "今天 $clock"
            1L -> "明天 $clock"
            in 2L..6L -> "${WEEKDAYS[day.dayOfWeek.value - 1]} $clock"
            else -> {
                val year = if (day.year != today.year && (diff > 180 || diff < -180)) "${day.year}年" else ""
                "$year${day.monthValue}月${day.dayOfMonth}日 $clock"
            }
        }
    }

    /** Friendly local time, or the original text when it is not a timestamp. */
    fun friendlyOrRaw(raw: String?, zone: ZoneId = ZoneId.systemDefault(), today: LocalDate = LocalDate.now(zone)): String {
        val at = parse(raw, zone) ?: return raw?.trim().orEmpty()
        return friendly(at, today)
    }

    fun scheduleKindLabel(kind: String): String = when (kind.trim().lowercase()) {
        "" -> ""
        "once", "one-time", "onetime", "at" -> "一次性"
        "minutely" -> "按分钟"
        "hourly" -> "每小时"
        "daily" -> "每天"
        "weekly" -> "每周"
        "monthly" -> "每月"
        "yearly" -> "每年"
        "cron", "rrule", "recurring", "interval" -> "循环"
        else -> kind
    }
}
