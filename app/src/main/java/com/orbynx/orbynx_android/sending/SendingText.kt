package com.orbynx.orbynx_android.sending

import com.orbynx.orbynx_android.devices.fileSize
import com.orbynx.orbynx_android.files.mac.files

// The words for files that this phone sends.

private val Sending.names get() = if (count > 1) "$title and ${count - 1} more" else title

/** The title of a notification. */
val Sending.headline: String
    get() = when (state) {
        Sending.State.Waiting, Sending.State.Running -> "Sending $names"
        is Sending.State.Finished -> "Sent $names"
        is Sending.State.Failed -> if (count == 1) "$title was not sent" else "${files(count)} were not sent"
    }

/** A row in the panel, which has its own title. */
val Sending.shortTitle: String get() = names

val Sending.detail: String
    get() = when (val state = state) {
        Sending.State.Waiting -> if (sent > 0) "Waiting for $mac · ${fileSize(sent)} of ${fileSize(size)}" else "Waiting for $mac"
        Sending.State.Running -> "${fileSize(sent)} of ${fileSize(size)}" + (if (bytesPerSecond > 0) " · ${fileSize(bytesPerSecond)}/s" else "") + " · To $mac"
        is Sending.State.Finished -> if (state.skipped > 0) "On $mac, but ${files(state.skipped)} couldn't be read" else "On $mac · ${fileSize(size)}"
        is Sending.State.Failed -> state.message
    }

/** What to know about a Mac that gets nothing now. */
val Receiver.hint: String?
    get() = when (readiness) {
        Receiver.Readiness.Ready -> null
        Receiver.Readiness.Offline -> "$name isn't connected. Open Orbynx there, on the same network."
        Receiver.Readiness.Outdated -> "$name needs a newer Orbynx."
    }

/** Such as "3 files · 24 MB". */
fun trayTitle(files: List<TrayFile>): String = "${files(files.size)} · ${fileSize(files.sumOf { it.size })}"

/** What couldn't be added. `null` if everything was. */
fun leftOutText(count: Int): String? = when (count) {
    0 -> null
    1 -> "1 file couldn't be added."
    else -> "$count files couldn't be added."
}
