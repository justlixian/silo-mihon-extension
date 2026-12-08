package eu.kanade.tachiyomi.source.model

// Compile-time stand-in for Hyoukan's entry type API; see TextApi.kt.

enum class EntryType {
    COMIC,
    BOOK,
}

interface EntryTypeSource {
    fun entryTypeOf(manga: SManga): EntryType? = null
}
