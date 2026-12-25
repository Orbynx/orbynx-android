package com.orbynx.orbynx_android.communication

import com.google.protobuf.CodedOutputStream
import com.google.protobuf.MessageLite
import com.orbynx.protocol.PageRequest

/** One part of a long list. Each message with a list has these three fields. */
data class Page<Item>(
    val items: List<Item>,
    /** Where the next page starts. Only this phone knows what it means. `null` on the last page. */
    val next: String? = null,
    /** How many items all pages have together, when this one was made. */
    val total: Int,
)

/** The `next` of the page before, unchanged. `null` for the first page. */
val PageRequest.cursorOrNull: String? get() = if (hasCursor()) cursor else null

/** The most items in one page. A page can have fewer and still not be the last. */
const val MAX_PAGE_ITEMS = 200

/** All items of a page together, encoded. It leaves room for the rest of the message in one frame. */
const val MAX_PAGE_BYTES = 56_000

/** The field of the items in every list. */
private const val ITEMS_FIELD = 2

/**
 * The page that begins with [rest], which has everything that is still to come.
 * It ends early if its items would not fit in one frame.
 */
fun <Source, Item : MessageLite> firstPage(
    rest: List<Source>,
    request: PageRequest,
    total: Int,
    cursor: (Source) -> String,
    item: (Source) -> Item,
): Page<Item> {
    val items = ArrayList<Item>()
    var bytes = 0
    for (source in rest.take(request.limit.coerceIn(1, MAX_PAGE_ITEMS))) {
        val next = item(source)
        bytes += CodedOutputStream.computeMessageSize(ITEMS_FIELD, next)
        if (items.isNotEmpty() && bytes > MAX_PAGE_BYTES) break
        items += next
    }
    return Page(items, if (items.size < rest.size) cursor(rest[items.size - 1]) else null, total)
}
