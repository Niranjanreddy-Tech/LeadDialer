package com.adyapan.leaddialer

import com.google.firebase.firestore.DocumentSnapshot
import java.util.Calendar
import java.util.Locale

/**
 * Single helper for individual per-employee weekly off days.
 *
 * Stored in Firestore at: `users/{uid}.weeklyOffDays` (List<String>, e.g. ["Tuesday"], ["Wednesday"], ["Saturday", "Sunday"]).
 * Falls back to `["Tuesday"]` when unset so existing employees continue working unchanged.
 */
object WeeklyOffManager {

    val DEFAULT_DAYS: Set<Int> = setOf(Calendar.TUESDAY)

    val ALL_DAY_NAMES = listOf(
        "Monday",
        "Tuesday",
        "Wednesday",
        "Thursday",
        "Friday",
        "Saturday",
        "Sunday"
    )

    fun daysFromDocument(doc: DocumentSnapshot?): Set<Int> {
        if (doc == null || !doc.exists()) return DEFAULT_DAYS
        return parseDays(doc.get("weeklyOffDays"))
    }

    fun parseDays(raw: Any?): Set<Int> {
        val tokens: List<String> = when (raw) {
            is List<*> -> raw.mapNotNull { it?.toString()?.trim() }
            is String -> raw.split(",", "|", ";", "/").map { it.trim() }
            else -> emptyList()
        }
        val parsed = tokens.mapNotNull { parseSingleDay(it) }.toSet()
        return if (parsed.isNotEmpty()) parsed else DEFAULT_DAYS
    }

    fun parseSingleDay(input: String): Int? = when (input.trim().lowercase(Locale.US)) {
        "mon", "monday" -> Calendar.MONDAY
        "tue", "tues", "tuesday" -> Calendar.TUESDAY
        "wed", "weds", "wednesday" -> Calendar.WEDNESDAY
        "thu", "thur", "thurs", "thursday" -> Calendar.THURSDAY
        "fri", "friday" -> Calendar.FRIDAY
        "sat", "saturday" -> Calendar.SATURDAY
        "sun", "sunday" -> Calendar.SUNDAY
        else -> null
    }

    fun dayName(calendarDay: Int): String = when (calendarDay) {
        Calendar.MONDAY -> "Monday"
        Calendar.TUESDAY -> "Tuesday"
        Calendar.WEDNESDAY -> "Wednesday"
        Calendar.THURSDAY -> "Thursday"
        Calendar.FRIDAY -> "Friday"
        Calendar.SATURDAY -> "Saturday"
        Calendar.SUNDAY -> "Sunday"
        else -> "Tuesday"
    }

    fun formatDays(days: Set<Int>): List<String> {
        val ordered = listOf(
            Calendar.MONDAY,
            Calendar.TUESDAY,
            Calendar.WEDNESDAY,
            Calendar.THURSDAY,
            Calendar.FRIDAY,
            Calendar.SATURDAY,
            Calendar.SUNDAY
        )
        return ordered.filter { it in days }.map { dayName(it) }
    }

    fun formatLabel(days: Set<Int>): String =
        formatDays(days).ifEmpty { listOf("Tuesday") }.joinToString(", ")

    fun isWeeklyOff(cal: Calendar, offDays: Set<Int>): Boolean {
        val effective = if (offDays.isEmpty()) DEFAULT_DAYS else offDays
        return cal.get(Calendar.DAY_OF_WEEK) in effective
    }
}
