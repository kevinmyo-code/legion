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
    private val MORNING = 5..11
    private val AFTERNOON = 12..16
    private val EVENING = 17..20

    /** 18:32 "six thirty-two in the evening", 09:05 "nine oh five in the morning", 12:00 "noon", 00:00 "midnight". */
    fun words(t: LocalTime): String {
        if (t.minute == 0 && t.hour == 0) return "midnight"
        if (t.minute == 0 && t.hour == NOON) return "noon"
        val hour = SpokenMoney.number(((t.hour + HOURS_ON_A_DIAL - 1) % HOURS_ON_A_DIAL + 1).toLong())
        val minutes = when {
            t.minute == 0 -> "o'clock"
            t.minute < OH_BELOW -> "oh ${SpokenMoney.number(t.minute.toLong())}"
            else -> SpokenMoney.number(t.minute.toLong())
        }
        val part = when (t.hour) {
            in MORNING -> "in the morning"
            in AFTERNOON -> "in the afternoon"
            in EVENING -> "in the evening"
            else -> "at night"
        }
        return "$hour $minutes $part"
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
