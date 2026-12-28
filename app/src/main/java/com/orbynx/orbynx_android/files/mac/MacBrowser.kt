package com.orbynx.orbynx_android.files.mac

import com.orbynx.orbynx_android.communication.Page
import com.orbynx.orbynx_android.communication.isFolder
import com.orbynx.orbynx_android.devices.session.MacFileError
import com.orbynx.protocol.FileEntry
import com.orbynx.protocol.PageRequest
import com.orbynx.protocol.pageRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One folder of a Mac, as far as it is loaded. */
data class MacFolder(
    /** The exact names from the top. Empty for the top, which has the shared folders. */
    val path: List<String> = emptyList(),
    val entries: List<FileEntry> = emptyList(),
    /** How many there are, loaded or not. */
    val total: Int = 0,
    /** Where the next page starts. `null` if everything is here. */
    val next: String? = null,
    val isLoading: Boolean = false,
    /** Whether the user asked for it again and waits. */
    val isRefreshing: Boolean = false,
    /** Whether the first page has been here. */
    val isLoaded: Boolean = false,
    val error: MacFileError? = null,
    /** The names of the files that the user picked. */
    val selection: Set<String> = emptySet(),
) {
    val address: String get() = path.joinToString("/")
    val selected: List<FileEntry> get() = entries.filter { it.name in selection }
}

/**
 * Where the user is in the shared folders of one Mac. The folders above the
 * current one are kept, so that going back shows them at once. Names stay in
 * memory only. Call it from the main thread.
 */
class MacBrowser(
    private val scope: CoroutineScope,
    /** Throws a [MacFileError]. */
    private val list: suspend (path: String, PageRequest) -> Page<FileEntry>,
) {
    private val above = ArrayDeque<MacFolder>()
    private val _folder = MutableStateFlow(MacFolder())
    val folder: StateFlow<MacFolder> = _folder.asStateFlow()
    private var loading: Job? = null

    /**
     * The folder came into view. What is here is shown at once, but the Mac
     * is always asked again: its user may share something else now.
     */
    fun appear() {
        if (!folder.value.isLoading) loadAgain()
    }

    fun open(entry: FileEntry) {
        if (!entry.isFolder) return
        // What is loading now is not needed any more, but it isn't complete either.
        above.addLast(stopped(folder.value).copy(selection = emptySet()))
        _folder.value = MacFolder(folder.value.path + entry.name)
        loadAgain()
    }

    /** @return `false` at the top. */
    fun goUp(): Boolean {
        if (above.isEmpty()) return false
        goTo(above.size - 1)
        return true
    }

    /** @param depth 0 for the top. */
    fun goTo(depth: Int) {
        if (depth !in above.indices) return
        loading?.cancel()
        while (above.size > depth + 1) above.removeLast()
        _folder.value = above.removeLast()
        appear()
    }

    /** The user wants to see what is new. */
    fun reload() {
        loadAgain()
        _folder.update { it.copy(isRefreshing = it.isLoading && it.isLoaded) }
    }

    /** From the start, and as much as is here. That stays until the answer has come. */
    private fun loadAgain() = load(cursor = null, atLeast = folder.value.entries.size)

    /** The end of the list came into view. */
    fun loadMore() {
        val now = folder.value
        if (!now.isLoading && now.error == null && now.next != null) load(now.next, atLeast = 0)
    }

    fun toggle(entry: FileEntry) {
        if (entry.isFolder) return
        _folder.update { it.copy(selection = if (entry.name in it.selection) it.selection - entry.name else it.selection + entry.name) }
    }

    /** Only what is loaded. */
    fun selectAll() = _folder.update { folder -> folder.copy(selection = folder.entries.filterNot { it.isFolder }.mapTo(HashSet()) { it.name }) }

    fun clearSelection() = _folder.update { it.copy(selection = emptySet()) }

    private fun stopped(folder: MacFolder): MacFolder {
        loading?.cancel()
        return folder.copy(isLoading = false, isRefreshing = false)
    }

    /** Loads one page, and more until there are [atLeast] entries. */
    private fun load(cursor: String?, atLeast: Int) {
        loading?.cancel()
        _folder.update { it.copy(isLoading = true, error = null) }
        val address = folder.value.address
        loading = scope.launch {
            try {
                val loaded = mutableListOf<FileEntry>()
                var next = cursor
                var total: Int
                do {
                    val page = list(address, pageRequest {
                        limit = PAGE_SIZE
                        next?.let { this.cursor = it }
                    })
                    loaded += page.items
                    next = page.next
                    total = page.total
                } while (next != null && page.items.isNotEmpty() && loaded.size < atLeast)
                _folder.update { now ->
                    // A file that was renamed between two pages can come twice.
                    val entries = (if (cursor == null) loaded else now.entries + loaded).distinctBy { it.name }
                    now.copy(
                        entries = entries, total = total, next = next, isLoading = false, isRefreshing = false, isLoaded = true,
                        selection = now.selection intersect entries.mapTo(HashSet()) { it.name },
                    )
                }
            } catch (e: MacFileError) {
                _folder.update { now ->
                    // Names that the Mac doesn't show any more are not for this phone either.
                    if (e is MacFileError.NoAccess || e is MacFileError.NotFound) MacFolder(now.path, error = e)
                    else now.copy(isLoading = false, isRefreshing = false, error = e)
                }
            }
        }
    }

    private companion object {
        const val PAGE_SIZE = 100
    }
}
