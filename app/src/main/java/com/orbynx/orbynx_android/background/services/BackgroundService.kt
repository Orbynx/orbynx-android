package com.orbynx.orbynx_android.background.services

/**
 * Work for linked Macs that goes on when the app is closed. It knows nothing
 * about Android services: a `ForegroundService` creates it and keeps it alive.
 */
interface BackgroundService {
    /** Works until cancelled. Returns early only if it can't work at all. */
    suspend fun run()
}
