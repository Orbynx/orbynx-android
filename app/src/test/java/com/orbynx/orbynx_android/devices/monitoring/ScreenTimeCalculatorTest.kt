package com.orbynx.orbynx_android.devices.monitoring

import com.orbynx.orbynx_android.communication.screenTimeApp
import com.orbynx.protocol.ScreenTime
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenTimeCalculatorTest {
    private var zone = ZoneId.of("Asia/Kolkata")
    private val today = LocalDate.parse("2026-12-23")

    /** `"22T23:30"` in December 2026, or a whole local time. */
    private fun at(time: String): Long =
        LocalDateTime.parse(if (time.length > 11) time else "2026-12-$time").atZone(zone).toInstant().toEpochMilli()

    private fun shown(time: String, app: String, activity: String = "Main") = UsageEvent.Shown(at(time), app, activity)
    private fun hidden(time: String, app: String, activity: String = "Main") = UsageEvent.Hidden(at(time), app, activity)
    private fun stopped(time: String, app: String, activity: String = "Main") = UsageEvent.Stopped(at(time), app, activity)
    private fun off(time: String) = UsageEvent.AllHidden(at(time))

    private fun days(now: String, vararg events: UsageEvent, first: LocalDate = today): List<ScreenTime.Day> =
        ScreenTimeCalculator(zone).days(events.asSequence(), first, java.time.Instant.ofEpochMilli(at(now))) { it.uppercase() }

    private fun ScreenTime.Day.byApp() = appsList.associate { it.id to it.seconds }

    @Test fun addsUpAppsAndHours() {
        val day = days(
            "23T12:00",
            shown("23T09:50", "maps"), hidden("23T10:10", "maps"),
            shown("23T10:10", "mail"), hidden("23T10:15", "mail"),
            shown("23T11:00", "maps"), hidden("23T11:01", "maps"),
        ).single()
        assertEquals("2026-12-23", day.date)
        assertEquals(26 * 60, day.seconds)
        assertEquals(listOf(screenTimeApp("maps", "MAPS", 21 * 60), screenTimeApp("mail", "MAIL", 5 * 60)), day.appsList)
        assertEquals(24, day.hoursList.size)
        assertEquals(listOf(10, 15, 1), day.hoursList.slice(9..11).map { it / 60 })
        assertEquals(day.seconds, day.hoursList.sum())
    }

    @Test fun movingBetweenActivitiesOfOneAppHasNoGapAndNoOverlap() {
        val day = days(
            "23T12:00",
            shown("23T10:00", "mail", "List"), hidden("23T10:05", "mail", "List"),
            shown("23T10:05", "mail", "Letter"), hidden("23T10:20", "mail", "Letter"),
        ).single()
        assertEquals(mapOf("mail" to 1200), day.byApp())
    }

    @Test fun twoAppsSideBySideCountOnceInTheTotal() {
        val day = days(
            "23T12:00",
            shown("23T10:00", "maps"), shown("23T10:10", "mail"), hidden("23T10:20", "maps"), hidden("23T10:30", "mail"),
        ).single()
        assertEquals(1800, day.seconds)
        assertEquals(mapOf("maps" to 1200, "mail" to 1200), day.byApp())
    }

    @Test fun whatIsOnScreenNowCountsUntilNow() {
        assertEquals(60, days("23T10:01", shown("23T10:00", "maps")).single().seconds)
    }

    @Test fun turningTheScreenOffEndsEverything() {
        val day = days("23T12:00", shown("23T10:00", "maps"), off("23T10:01"), hidden("23T10:05", "maps")).single()
        assertEquals(60, day.seconds)
    }

    /** A killed app is never reported as hidden. Seen on Android 17. */
    @Test fun anAppThatWasKilledDoesNotCountOn() {
        val day = days(
            "23T12:00",
            shown("23T10:00", "maps"), stopped("23T10:01", "maps"),
            shown("23T10:30", "mail"), hidden("23T10:31", "mail"), stopped("23T10:31:02", "mail"),
        ).single()
        assertEquals(mapOf("maps" to 60, "mail" to 60), day.byApp())
    }

    /** Two windows of one screen: the first stops after the second is shown. */
    @Test fun aLateStopOfTheOldWindowDoesNotEndTheNewOne() {
        val day = days(
            "23T12:00",
            shown("23T10:00", "mail"), hidden("23T10:01", "mail"), shown("23T10:01", "mail"), stopped("23T10:01:02", "mail"),
            hidden("23T10:05", "mail"),
        ).single()
        assertEquals(mapOf("mail" to 300), day.byApp())
    }

    @Test fun midnightSplitsTheTimeAndEmptyDaysStay() {
        val days = days("23T12:00", shown("21T23:30", "maps"), hidden("22T00:15", "maps"), first = today.minusDays(3))
        assertEquals(listOf("2026-12-20", "2026-12-21", "2026-12-22", "2026-12-23"), days.map { it.date })
        assertEquals(listOf(0, 1800, 900, 0), days.map { it.seconds })
        assertEquals(1800, days[1].hoursList[23])
        assertEquals(900, days[2].hoursList[0])
        assertTrue(days.last().appsList.isEmpty())
    }

    @Test fun oddRecordsDoNoHarm() {
        // Hidden without being shown, a clock that was set back, and an event after now.
        val day = days(
            "23T12:00",
            hidden("23T09:00", "mail"), shown("23T10:00", "maps"), hidden("23T09:30", "maps"),
            shown("23T11:59", "mail"), hidden("23T12:30", "mail"),
        ).single()
        assertEquals(mapOf("mail" to 60), day.byApp())
    }

    @Test fun onlyTheMostUsedAppsAreSent() {
        val events = (1..20).flatMap { listOf(shown("23T10:%02d".format(it), "app$it"), hidden("23T10:%02d:%02d".format(it, it), "app$it")) }
        val day = days("23T12:00", *events.toTypedArray()).single()
        assertEquals((20 downTo 9).map { "app$it" }, day.appsList.map { it.id })
        assertEquals((1..20).sum(), day.seconds)
    }

    /** On 25 October 2026, the hour from 2:00 comes twice in Berlin. */
    @Test fun aDayWithAnExtraHour() {
        zone = ZoneId.of("Europe/Berlin")
        val day = days(
            "2026-10-25T12:00", shown("2026-10-25T01:00", "maps"), hidden("2026-10-25T04:00", "maps"),
            first = LocalDate.parse("2026-10-25"),
        ).single()
        assertEquals(4 * 3600, day.seconds)
        assertEquals(listOf(3600, 7200, 3600, 0), day.hoursList.slice(1..4))
    }
}
