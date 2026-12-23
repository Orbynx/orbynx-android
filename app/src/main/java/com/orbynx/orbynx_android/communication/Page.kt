package com.orbynx.orbynx_android.communication

import kotlinx.serialization.Serializable

/** Which part of a long list a Mac asks for. Shared contract with the Mac. */
@Serializable
data class PageRequest(
    /** The most items to send, 1 to [MAX_LIMIT]. A page can have fewer and still not be the last. */
    val limit: Int,
    /** [Page.next] of the page before, unchanged. `null` for the first page. */
    val cursor: String? = null,
) {
    companion object {
        const val MAX_LIMIT = 200
    }
}

/** One part of a long list. Shared contract with the Mac. */
@Serializable
data class Page<T>(
    val items: List<T>,
    /** Where the next page starts. Only the phone knows what it means. `null` on the last page. */
    val next: String? = null,
    /** How many items all pages have together, when this one was made. */
    val total: Int,
)
