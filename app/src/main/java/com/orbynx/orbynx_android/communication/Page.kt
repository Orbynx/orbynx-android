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

/** All items of a page together, encoded. It leaves room for the rest of the message in one frame. */
const val MAX_PAGE_BYTES = 56_000

/**
 * The page that begins with [rest], which has everything that is still to come.
 * It ends early if its items would not fit in one frame.
 */
fun <Source, Item> firstPage(
    rest: List<Source>,
    request: PageRequest,
    total: Int,
    encodedSize: (Item) -> Int,
    cursor: (Source) -> String,
    item: (Source) -> Item,
): Page<Item> {
    val items = ArrayList<Item>()
    var bytes = 0
    for (source in rest.take(request.limit.coerceIn(1, PageRequest.MAX_LIMIT))) {
        val next = item(source)
        bytes += encodedSize(next) + 1 // The comma.
        if (items.isNotEmpty() && bytes > MAX_PAGE_BYTES) break
        items += next
    }
    return Page(items, if (items.size < rest.size) cursor(rest[items.size - 1]) else null, total)
}
