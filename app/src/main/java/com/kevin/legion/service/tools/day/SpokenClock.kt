package com.kevin.legion.service.tools.day

import com.kevin.legion.ai.offsetText
import com.kevin.legion.finance.SpokenMoney
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/**
 * His local time as the model should say it, made by code (12-04). `day get_current_time` returned
 * "6:32 PM (America/Chicago, the phone's own clock)" while the prompt's clock said "UTC-06:00", and the
 * voice rule asks for times in words: the model had to turn one into the other, and once said "twelve
 * thirty-two at night", the UTC hour. The reading names no zone (never an IANA id, CLAUDE.md section 1),
 * says in words that it is already his local time, and carries the words to say, so nothing is left
 * to convert.
 */
internal object SpokenClock {
    private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("h:mm a 'on' EEEE, MMMM d, yyyy", Locale.US)

    private const val NOON = 12
    private const val HOURS_ON_A_DIAL = 12
    private const val OH_BELOW = 10
    private const val MORNING_FROM = 5
    private const val EVENING_FROM = 17
    private const val NIGHT_FROM = 21

    /** 18:32 "six thirty-two in the evening", 09:05 "nine oh five in the morning", 12:00 "noon", 00:00 "midnight". */
    fun words(t: LocalTime): String = when {
        t.minute == 0 && t.hour == 0 -> "midnight"
        t.minute == 0 && t.hour == NOON -> "noon"
        else -> "${dialHour(t.hour)} ${minuteWords(t.minute)} ${partOfDay(t.hour)}"
    }

    private fun dialHour(hour: Int): String =
        SpokenMoney.number(((hour + HOURS_ON_A_DIAL - 1) % HOURS_ON_A_DIAL + 1).toLong())

    private fun minuteWords(minute: Int): String = when {
        minute == 0 -> "o'clock"
        minute < OH_BELOW -> "oh ${SpokenMoney.number(minute.toLong())}"
        else -> SpokenMoney.number(minute.toLong())
    }

    private fun partOfDay(hour: Int): String = when {
        hour < MORNING_FROM -> "at night"
        hour < NOON -> "in the morning"
        hour < EVENING_FROM -> "in the afternoon"
        hour < NIGHT_FROM -> "in the evening"
        else -> "at night"
    }

    /**
     * [now] read for the model: "six thirty-two in the evening (6:32 PM on Friday, December 4, 2026),
     * his local time, UTC-06:00, already in his zone". The offset is the zone's only name.
     */
    fun reading(now: ZonedDateTime): String =
        "${words(now.toLocalTime())} (${now.format(STAMP)}), his local time, UTC${offsetText(now)}, " +
            "already in his zone"

    /** `day get_current_time`'s message: [reading], then today's and tomorrow's dates (no date arithmetic left). */
    fun message(now: ZonedDateTime): String {
        val tomorrow = now.toLocalDate().plusDays(1)
        val tomorrowDay = tomorrow.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.US)
        return "It is ${reading(now)}: say it as it is, never converted. " +
            "Today is ${now.toLocalDate()}; tomorrow is $tomorrowDay $tomorrow."
    }
}
