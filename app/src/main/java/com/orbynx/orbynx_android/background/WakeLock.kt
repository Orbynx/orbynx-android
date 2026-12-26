package com.orbynx.orbynx_android.background

import android.annotation.SuppressLint
import android.content.Context
import android.os.PowerManager
import kotlinx.coroutines.awaitCancellation

/** Until cancelled. The screen can turn off, but the processor goes on. */
@SuppressLint("WakelockTimeout") // A large file takes as long as it takes. A Mac that is gone ends the transfer.
suspend fun Context.stayAwake() {
    val lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "orbynx:transfer")
    lock.acquire()
    try {
        awaitCancellation()
    } finally {
        lock.release()
    }
}
