package eu.kanade.tachiyomi.source.text

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SChapter
import kotlinx.serialization.Serializable
import java.io.InputStream

// Compile-time stand-ins for Hyoukan's text source API (source-api/.../source/text).
// They are only ever compiled against (compileOnly): the app provides the real classes at runtime,
// so the names, packages and signatures here must match Hyoukan's exactly.

@Serializable
data class TextPage(
    val index: Int,
    val url: String = "",
    val text: String = "",
    val kind: Kind = Kind.HTML,
    val baseHref: String? = null,
    val name: String? = null,
    val wordCount: Int? = null,
) {
    enum class Kind { HTML, PLAIN }
}

data class TextCapabilities(
    val TOC: Boolean = false,
    val SEARCH: Boolean = false,
    val ANNOTATIONS: Boolean = false,
    val IMAGES: Boolean = false,
    val VERTICAL_WRITING: Boolean = false,
    val RUBY: Boolean = false,
)

data class TocEntry(
    val label: String,
    val href: String,
    val children: List<TocEntry> = emptyList(),
    val pageIndex: Int? = null,
)

data class TextSearchHit(
    val pageIndex: Int,
    val snippet: String,
    val matchOffset: Int = 0,
    val documentOffset: Int = 0,
    val documentLength: Int = 0,
)

interface TextSource : Source {
    val textCapabilities: TextCapabilities get() = TextCapabilities()

    suspend fun getTextPageList(chapter: SChapter): List<TextPage>
}

interface TextIncrementalSource {
    suspend fun getTextPageIndex(chapter: SChapter): List<TextPage>

    suspend fun getTextPageText(chapter: SChapter, page: TextPage): String?
}

interface TextTocSource {
    suspend fun getTableOfContents(chapter: SChapter): List<TocEntry>
}

interface TextSearchSource {
    suspend fun searchInChapter(chapter: SChapter, query: String): List<TextSearchHit>
}

interface TextResourceSource {
    fun openResource(absoluteUrl: String): InputStream?

    fun contentTypeFor(absoluteUrl: String): String? = null
}

interface TextBaseUrlSource {
    fun baseUrlFor(page: TextPage): String
}

interface EpubArchiveSource {
    fun releaseResourceReader(chapterUrl: String)

    fun releaseAllResourceReaders()
}
