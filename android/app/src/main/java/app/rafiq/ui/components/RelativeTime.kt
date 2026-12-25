package app.rafiq.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import app.rafiq.R
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime

fun parseIsoInstantOrNull(iso: String?): Instant? {
    if (iso.isNullOrBlank()) return null
    return runCatching { Instant.parse(iso.trim()) }
        .recoverCatching { OffsetDateTime.parse(iso.trim()).toInstant() }
        .getOrNull()
}

fun isWithinLastDays(
    iso: String?,
    days: Long,
    now: Instant = Instant.now(),
): Boolean {
    val instant = parseIsoInstantOrNull(iso) ?: return true
    val cutoff = now.minus(Duration.ofDays(days))
    return !instant.isBefore(cutoff)
}

@Composable
fun relativeTimeLabel(
    iso: String?,
    now: Instant = Instant.now(),
): String {
    val instant = parseIsoInstantOrNull(iso) ?: return iso.orEmpty()
    val seconds = Duration.between(instant, now).seconds.coerceAtLeast(0L)
    val minutes = seconds / 60L
    val hours = minutes / 60L
    val days = hours / 24L
    return when {
        minutes < 1L -> stringResource(R.string.relative_time_just_now)
        minutes < 60L -> pluralStringResource(R.plurals.relative_time_minutes_ago, minutes.toInt(), minutes.toInt())
        hours < 24L -> pluralStringResource(R.plurals.relative_time_hours_ago, hours.toInt(), hours.toInt())
        else -> pluralStringResource(R.plurals.relative_time_days_ago, days.toInt(), days.toInt())
    }
}
