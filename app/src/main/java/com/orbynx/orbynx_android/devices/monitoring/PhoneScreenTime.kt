package com.orbynx.orbynx_android.devices.monitoring

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Process
import com.orbynx.orbynx_android.communication.ScreenTime
import com.orbynx.orbynx_android.devices.ThisPhone
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/**
 * How long this phone's apps were on screen, from the system's usage records.
 *
 * The user must allow it in the system settings. What it returns is private:
 * it only leaves this phone in a session with a linked Mac, and is never logged.
 */
class PhoneScreenTime(private val context: Context) {
    /** Whether the user allowed "Usage access" for Orbynx. */
    fun isAllowed(): Boolean = context.getSystemService(AppOpsManager::class.java)
        .checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) == AppOpsManager.MODE_ALLOWED

    /** The last days: now, every few minutes, and soon after the user allowed it. */
    fun reports(): Flow<ScreenTime> = flow {
        while (true) {
            val report = read()
            emit(report)
            delay(if (report.access) REFRESH_MILLIS else ACCESS_CHECK_MILLIS)
        }
    }.distinctUntilChanged().flowOn(Dispatchers.IO)

    /** Blocking. Reads a whole week of events. */
    fun read(): ScreenTime {
        if (!isAllowed()) return NO_ACCESS
        val zone = ZoneId.systemDefault()
        val now = Instant.now()
        val firstDay = now.atZone(zone).toLocalDate().minusDays(ScreenTime.DAYS - 1L)
        val events = try {
            // `null` until the phone was unlocked once after it started.
            context.getSystemService(UsageStatsManager::class.java)
                .queryEvents(firstDay.atStartOfDay(zone).toInstant().toEpochMilli(), now.toEpochMilli())
        } catch (_: SecurityException) {
            return NO_ACCESS // The user took it back just now.
        }
        val homeScreen = context.packageManager.resolveActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY,
        )?.activityInfo?.packageName
        val names = HashMap<String, String>()
        return ScreenTime(
            access = true,
            days = ScreenTimeCalculator(zone).days(
                events?.asSequence(ignoring = homeScreen) ?: emptySequence(), firstDay, now,
            ) { app -> names.getOrPut(app) { name(app) } },
        )
    }

    private fun name(app: String): String {
        val label = try {
            context.packageManager.run { getApplicationLabel(getApplicationInfo(app, 0)) }.toString()
        } catch (_: PackageManager.NameNotFoundException) {
            null // It was removed, or has no icon in the launcher.
        }
        return ThisPhone.printable(label, app.take(ScreenTime.MAX_NAME_LENGTH), ScreenTime.MAX_NAME_LENGTH)
    }

    private companion object {
        const val REFRESH_MILLIS = 5 * 60_000L
        const val ACCESS_CHECK_MILLIS = 2_000L
        val NO_ACCESS = ScreenTime(access = false, days = emptyList())
    }
}

/** The events that change what is on screen, without the app [ignoring]. */
private fun UsageEvents.asSequence(ignoring: String?): Sequence<UsageEvent> = sequence {
    val event = UsageEvents.Event()
    while (getNextEvent(event)) {
        when (event.eventType) {
            UsageEvents.Event.ACTIVITY_RESUMED, UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED -> {
                val app = event.packageName
                if (app == null || app == ignoring) continue
                val activity = event.className.orEmpty()
                yield(
                    when (event.eventType) {
                        UsageEvents.Event.ACTIVITY_RESUMED -> UsageEvent.Shown(event.timeStamp, app, activity)
                        UsageEvents.Event.ACTIVITY_PAUSED -> UsageEvent.Hidden(event.timeStamp, app, activity)
                        else -> UsageEvent.Stopped(event.timeStamp, app, activity)
                    },
                )
            }
            UsageEvents.Event.SCREEN_NON_INTERACTIVE, UsageEvents.Event.DEVICE_SHUTDOWN, UsageEvents.Event.DEVICE_STARTUP ->
                yield(UsageEvent.AllHidden(event.timeStamp))
        }
    }
}
