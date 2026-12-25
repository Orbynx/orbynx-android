package com.orbynx.orbynx_android.devices.monitoring

import com.orbynx.orbynx_android.communication.ScreenTimeLimits
import com.orbynx.protocol.ScreenTime
import com.orbynx.protocol.ScreenTimeKt
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** Something that changed which apps are on screen. */
sealed interface UsageEvent {
    val time: Long

    /** An activity came to the front. Two can be there at once, side by side. */
    data class Shown(override val time: Long, val app: String, val activity: String) : UsageEvent
    data class Hidden(override val time: Long, val app: String, val activity: String) : UsageEvent

    /** Follows [Hidden] after a moment. The only sign that an app which was killed left the screen. */
    data class Stopped(override val time: Long, val app: String, val activity: String) : UsageEvent

    /** The screen or the phone turned off, or the phone started. Nothing is on screen. */
    data class AllHidden(override val time: Long) : UsageEvent
}

/**
 * Adds up how long apps were on screen, by day, hour and app. Free of Android
 * classes.
 *
 * It uses single events because the system's own daily sums don't start at
 * midnight.
 */
class ScreenTimeCalculator(private val zone: ZoneId) {
    private class Tally {
        var total = 0L
        val hours = LongArray(24)
        val apps = HashMap<String, Long>()
    }

    /**
     * The days from [firstDay] until the one that contains [now].
     *
     * @param events in the order they happened. [now] ends what is still on screen.
     * @param name what the user calls an app.
     */
    fun days(events: Sequence<UsageEvent>, firstDay: LocalDate, now: Instant, name: (app: String) -> String): List<ScreenTime.Day> {
        val today = now.atZone(zone).toLocalDate()
        val tallies = generateSequence(firstDay) { it.plusDays(1) }.takeWhile { it <= today }.associateWith { Tally() }
        val onScreen = HashSet<Pair<String, String>>()
        val hiddenAt = HashMap<Pair<String, String>, Long>()
        var last = firstDay.atStartOfDay(zone).toInstant().toEpochMilli()

        fun advance(to: Long) {
            if (to <= last) return // The clock was set back.
            if (onScreen.isNotEmpty()) add(last, to, onScreen.mapTo(HashSet()) { it.first }, tallies)
            last = to
        }
        for (event in events) {
            advance(minOf(event.time, now.toEpochMilli()))
            when (event) {
                is UsageEvent.Shown -> onScreen += event.app to event.activity
                is UsageEvent.Hidden -> {
                    onScreen -= event.app to event.activity
                    hiddenAt[event.app to event.activity] = event.time
                }
                is UsageEvent.Stopped -> {
                    // Shown again right after it was hidden: this is about the old one, and the new one is still there.
                    val hidden = hiddenAt[event.app to event.activity]
                    if (hidden == null || event.time - hidden > STOP_DELAY_MILLIS) onScreen -= event.app to event.activity
                }
                is UsageEvent.AllHidden -> onScreen.clear()
            }
        }
        advance(now.toEpochMilli())

        return tallies.map { (day, tally) ->
            ScreenTimeKt.day {
                date = day.toString()
                seconds = wholeSeconds(tally.total)
                hours += tally.hours.map(::wholeSeconds)
                apps += tally.apps.entries.filter { it.value >= 1_000 }
                    .sortedByDescending { it.value }
                    .take(ScreenTimeLimits.MAX_APPS)
                    .map { (app, time) -> report(app, name(app), time) }
            }
        }
    }

    /** Splits the time at every full hour. */
    private fun add(from: Long, to: Long, apps: Set<String>, tallies: Map<LocalDate, Tally>) {
        var start = from
        while (start < to) {
            val time = Instant.ofEpochMilli(start).atZone(zone)
            val end = minOf(to, time.truncatedTo(ChronoUnit.HOURS).plusHours(1).toInstant().toEpochMilli())
            tallies[time.toLocalDate()]?.let { tally ->
                tally.total += end - start
                tally.hours[time.hour] += end - start
                for (app in apps) tally.apps.merge(app, end - start, Long::plus)
            }
            start = end
        }
    }

    private fun report(app: String, label: String, millis: Long): ScreenTime.App = ScreenTimeKt.app {
        id = app
        name = label
        seconds = wholeSeconds(millis)
    }

    private fun wholeSeconds(millis: Long) = (millis / 1_000).toInt()

    private companion object {
        /** The system stops an activity at most this long after it was hidden. */
        const val STOP_DELAY_MILLIS = 10_000L
    }
}
