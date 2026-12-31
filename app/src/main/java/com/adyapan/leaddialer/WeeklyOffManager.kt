package com.adyapan.leaddialer

import com.google.firebase.firestore.DocumentSnapshot
import java.util.Calendar
import java.util.Locale

/**
 * Single helper for individual per-employee weekly off days.
 *
 * Stored in Firestore at: `users/{uid}.weeklyOffDays` (List<String>, e.g. ["Wednesday"], ["Saturday", "Sunday"]).
 * No default Tuesday weekly off — only employees with explicit `weeklyOffDays` get a weekly off.
 */
object WeeklyOffManager {

    val DEFAULT_DAYS: Set<Int> = emptySet()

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
        return tokens.mapNotNull { parseSingleDay(it) }.toSet()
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
        else -> ""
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
        return ordered.filter { it in days }.map { dayName(it) }.filter { it.isNotEmpty() }
    }

    fun formatLabel(days: Set<Int>): String =
        formatDays(days).ifEmpty { emptyList() }.joinToString(", ").ifEmpty { "Not Set" }

    fun isWeeklyOff(cal: Calendar, offDays: Set<Int>): Boolean {
        if (offDays.isEmpty()) return false
        return cal.get(Calendar.DAY_OF_WEEK) in offDays
    }
}
