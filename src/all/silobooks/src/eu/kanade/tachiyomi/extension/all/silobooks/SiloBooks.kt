package eu.kanade.tachiyomi.extension.all.silobooks

import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.text.InputType
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.UnmeteredSource
import eu.kanade.tachiyomi.source.model.EntryType
import eu.kanade.tachiyomi.source.model.EntryTypeSource
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.text.EpubArchiveSource
import eu.kanade.tachiyomi.source.text.TextBaseUrlSource
import eu.kanade.tachiyomi.source.text.TextCapabilities
import eu.kanade.tachiyomi.source.text.TextIncrementalSource
import eu.kanade.tachiyomi.source.text.TextPage
import eu.kanade.tachiyomi.source.text.TextResourceSource
import eu.kanade.tachiyomi.source.text.TextSearchHit
import eu.kanade.tachiyomi.source.text.TextSearchSource
import eu.kanade.tachiyomi.source.text.TextSource
import eu.kanade.tachiyomi.source.text.TextTocSource
import eu.kanade.tachiyomi.source.text.TocEntry
import keiyoushi.annotation.Source
import keiyoushi.network.Fetch
import keiyoushi.network.get
import keiyoushi.source.KeiSource
import keiyoushi.source.SMangaUpdate
import keiyoushi.utils.firstInstanceOrNull
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.parseAs
import keiyoushi.zip.Entry
import keiyoushi.zip.readZipEntry
import keiyoushi.zip.zipDirectory
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.buffer
import java.io.IOException
import java.io.InputStream

/**
 * Reads EPUBs from a Silo server in Hyoukan's book reader.
 *
 * Every Silo ebook is one entry with one chapter. The chapter is not a list of images: the reader
 * asks for the book's spine documents (TextIncrementalSource) and for images, stylesheets and fonts
 * on the reserved book.internal origin (TextResourceSource), and both are range-read out of the
 * EPUB on the server, so a book is never downloaded in full.
 */
@Source
abstract class SiloBooks :
    KeiSource(),
    ConfigurableSource,
    UnmeteredSource,
    TextSource,
    TextIncrementalSource,
    TextTocSource,
    TextSearchSource,
    TextResourceSource,
    TextBaseUrlSource,
    EpubArchiveSource,
    EntryTypeSource {

    private val preferences: SharedPreferences by getPreferencesLazy()

    private val apiKey: String
        get() = preferences.getString(PREF_API_KEY, "")!!.trim()

    private val profilePref: String
        get() = preferences.getString(PREF_PROFILE, "")!!.trim()

    private val libraryIds: List<String>
        get() = preferences.getStringSet(PREF_LIBRARIES, emptySet()).orEmpty().sortedWith(compareBy({ it.length }, { it }))

    private val api: String
        get() = "$baseUrl/api/v2"

    @Volatile
    private var primaryProfileId: String? = null

    // Silo pages with cursors; Mihon asks for page numbers, so remember the cursor for the next page.
    private class NextCursor(val key: String, val page: Int, val index: Int, val cursor: String?)

    @Volatile
    private var nextCursor: NextCursor? = null

    // Parsed books, most recently used last. Resources and pages both look books up by key.
    private val books = object : LinkedHashMap<String, EpubBook>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, EpubBook>?) = size > MAX_BOOKS
    }

    // Book key -> the Silo URL of its EPUB, so an evicted book can be reopened by a resource request.
    private val archiveUrls = java.util.concurrent.ConcurrentHashMap<String, String>()

    override fun Headers.Builder.configureHeaders() = apply {
        set("User-Agent", "Mihon-Silo-EPUB")
    }

    override fun OkHttpClient.Builder.configureClient() = apply {
        addInterceptor(::authInterceptor)
    }

    private fun authInterceptor(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val key = apiKey
        if (key.isEmpty()) throw IOException("Set the API key in the source settings")

        val builder = request.newBuilder().header("Authorization", "Bearer $key")
        if (!request.url.encodedPath.endsWith("/profiles")) {
            builder.header("X-Profile-Id", profileId(chain, key))
        }
        val response = chain.proceed(builder.build())
        if (response.code == 401) {
            response.close()
            throw IOException("Silo rejected the API key. Check it in the source settings")
        }
        return response
    }

    private fun profileId(chain: Interceptor.Chain, key: String): String {
        profilePref.takeIf { it.isNotEmpty() }?.let { return it }
        primaryProfileId?.let { return it }

        val request = Request.Builder()
            .url("$api/profiles")
            .header("Authorization", "Bearer $key")
            .build()
        val profiles = chain.proceed(request).use { response ->
            if (!response.isSuccessful) throw IOException("Silo rejected the API key (HTTP ${response.code})")
            response.parseAs<ProfilesDto>().items
        }
        val id = (profiles.firstOrNull { it.isPrimary } ?: profiles.firstOrNull())?.id
            ?: throw IOException("This Silo account has no profiles")
        primaryProfileId = id
        return id
    }

    // Popular
    override suspend fun getPopularManga(page: Int): MangasPage = browse(page, "", "title", emptyList())

    // Latest
    override suspend fun getLatestUpdates(page: Int): MangasPage = browse(page, "", "-added_at", emptyList())

    // Search
    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val sort = filters.firstInstanceOrNull<SortFilter>()?.selected ?: "title"
        val libraries = filters.firstInstanceOrNull<LibraryGroup>()?.selected.orEmpty()
        return browse(page, query, sort, libraries)
    }

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? = null

    // Several libraries are read one after another: all of the first, then the second, and so on
    private suspend fun browse(page: Int, query: String, sort: String, libraries: List<String>): MangasPage {
        if (baseUrl.isBlank()) throw IOException("Set the server URL in the source settings")

        val libs = libraries.ifEmpty { libraryIds }.ifEmpty { listOf("") }
        val key = "$query|$sort|${libs.joinToString(",")}"
        var index = 0
        var cursor: String? = null
        if (page > 1) {
            val next = nextCursor?.takeIf { it.key == key && it.page == page }
                ?: return MangasPage(emptyList(), false)
            index = next.index
            cursor = next.cursor
        }

        val url = "$api/catalog".toHttpUrl().newBuilder()
            .addQueryParameter("type", "ebook")
            .addQueryParameter("limit", PAGE_SIZE.toString())
            .addQueryParameter("sort", sort)
            .addQueryParameter("skip_total", "true")
        if (libs[index].isNotEmpty()) url.addQueryParameter("library_id", libs[index])
        if (query.isNotBlank()) url.addQueryParameter("q", query)
        if (cursor != null) url.addQueryParameter("cursor", cursor)

        val catalog = client.get(url.build(), Fetch.XHR).parseAs<CatalogDto>()
        val moreCursor = catalog.page?.takeIf { it.hasMore }?.nextCursor
        val next = when {
            moreCursor != null -> NextCursor(key, page + 1, index, moreCursor)
            index + 1 < libs.size -> NextCursor(key, page + 1, index + 1, null)
            else -> null
        }
        nextCursor = next

        return MangasPage(catalog.items.map { it.toSManga(baseUrl) }, next != null)
    }

    // Filters: the library list comes from the server, so it is fetched in the background and cached
    override val supportsFilterFetching get() = true

    override suspend fun fetchFilterData(): JsonElement = client
        .get("$api/user/libraries", Fetch.XHR)
        .parseAs<JsonElement>()

    override fun getFilterList(data: JsonElement?): FilterList {
        val filters = mutableListOf<Filter<*>>(SortFilter())
        val libraries = parseItems(data, "ebook")
        if (libraries.isNotEmpty()) filters += LibraryGroup(libraries)
        return FilterList(filters)
    }

    private fun parseItems(data: JsonElement?, type: String? = null): List<Pair<String, String>> = (data as? JsonObject)?.get("items")?.jsonArray.orEmpty().mapNotNull {
        val obj = it.jsonObject
        if (type != null && obj["type"]?.jsonPrimitive?.content != type) return@mapNotNull null
        val id = obj["id"]?.jsonPrimitive?.content ?: return@mapNotNull null
        val name = obj["name"]?.jsonPrimitive?.content ?: id
        id to name
    }

    private class SortFilter : Filter.Select<String>("Sort by", SORT_LABELS) {
        val selected: String get() = SORT_VALUES[state]
    }

    private class LibraryCheckBox(val id: String, name: String) : Filter.CheckBox(name)

    private class LibraryGroup(libraries: List<Pair<String, String>>) : Filter.Group<LibraryCheckBox>("Libraries (none ticked uses the setting)", libraries.map { LibraryCheckBox(it.first, it.second) }) {
        val selected: List<String> get() = state.filter { it.state }.map { it.id }
    }

    // Details and chapters
    override fun getMangaUrl(manga: SManga) = baseUrl

    // The browse list already carries every detail field, so there is nothing more to fetch for details.
    // A book is a single chapter; its url is the book's content id.
    override suspend fun fetchMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate = SMangaUpdate(
        manga = { manga },
        chapters = {
            if (fetchChapters) {
                listOf(
                    SChapter.create().apply {
                        url = manga.url
                        name = manga.title
                        chapter_number = 1f
                    },
                )
            } else {
                chapters
            }
        },
    )

    override fun getChapterUrl(chapter: SChapter) = baseUrl

    override fun entryTypeOf(manga: SManga): EntryType? = EntryType.BOOK

    // Not an image chapter. Apps without the text API get an empty chapter instead of a crash.
    override suspend fun getPageList(chapter: SChapter): List<Page> = emptyList()

    // ----- Books -----

    override val textCapabilities: TextCapabilities
        get() = TextCapabilities(TOC = true, SEARCH = true, IMAGES = true)

    override suspend fun getTextPageList(chapter: SChapter): List<TextPage> {
        val book = openBook(chapter.url)
        return getTextPageIndex(chapter).mapNotNull { page ->
            val text = readDocument(book, page.url.removePrefix("${book.key}/")) ?: return@mapNotNull null
            page.copy(text = text)
        }
    }

    override suspend fun getTextPageIndex(chapter: SChapter): List<TextPage> {
        val book = openBook(chapter.url)
        return book.spine.mapIndexed { index, item ->
            val path = "${book.key}/${item.path}"
            TextPage(index = index, url = path, text = "", kind = TextPage.Kind.HTML, baseHref = path, name = item.title)
        }
    }

    override suspend fun getTextPageText(chapter: SChapter, page: TextPage): String? {
        val book = openBook(chapter.url)
        return readDocument(book, page.url.removePrefix("${book.key}/"))
    }

    override suspend fun getTableOfContents(chapter: SChapter): List<TocEntry> {
        val book = openBook(chapter.url)

        fun convert(nodes: List<TocNode>): List<TocEntry> = nodes
            .filter { it.href.isNotBlank() }
            .map { TocEntry(label = it.label, href = "${book.key}/${it.href}", children = convert(it.children)) }
        return convert(book.toc)
    }

    override suspend fun searchInChapter(chapter: SChapter, query: String): List<TextSearchHit> {
        val needle = query.trim()
        if (needle.isEmpty()) return emptyList()
        val book = openBook(chapter.url)
        val hits = mutableListOf<TextSearchHit>()
        for ((index, item) in book.spine.withIndex()) {
            if (hits.size >= MAX_SEARCH_HITS) break
            val markup = readDocument(book, item.path) ?: continue
            hits += findHits(plainTextOf(markup), needle, index)
        }
        return hits.take(MAX_SEARCH_HITS)
    }

    // Pages are loaded from book.internal/<book key>/<path inside the EPUB>, so a relative
    // "../images/plate.jpg" resolves to a path that openResource() can look up.
    override fun baseUrlFor(page: TextPage): String {
        val path = (page.baseHref?.takeIf { it.isNotBlank() } ?: page.url)
            .substringBefore('#').substringBefore('?').trim().trim('/')
        val dir = normalizePath(path.substringBeforeLast('/', ""))
        return if (dir.isEmpty()) ARCHIVE_ORIGIN else "$ARCHIVE_ORIGIN$dir/"
    }

    // The reader calls this on a background thread for every image, stylesheet and font.
    override fun openResource(absoluteUrl: String): InputStream? {
        if (!absoluteUrl.startsWith(ARCHIVE_ORIGIN, ignoreCase = true)) return null
        val path = normalizePath(
            percentDecode(absoluteUrl.substring(ARCHIVE_ORIGIN.length).substringBefore('#').substringBefore('?')),
        )
        val key = path.substringBefore('/')
        val inner = path.substringAfter('/', "")
        if (key.isEmpty() || inner.isEmpty()) return null
        return try {
            runBlocking {
                val book = bookByKey(key) ?: return@runBlocking null
                val entry = book.index.find(inner) ?: return@runBlocking null
                client.readZipEntry(book.archiveUrl, entry, headers).buffer().inputStream()
            }
        } catch (_: IOException) {
            null
        }
    }

    // Let the reader decide from the file extension.
    override fun contentTypeFor(absoluteUrl: String): String? = null

    override fun releaseResourceReader(chapterUrl: String) {
        synchronized(books) { books.remove(keyOf(chapterUrl)) }
    }

    override fun releaseAllResourceReaders() {
        synchronized(books) { books.clear() }
    }

    private fun keyOf(contentId: String) = contentId.replace(UNSAFE_KEY, "_")

    private suspend fun openBook(contentId: String): EpubBook {
        val key = keyOf(contentId)
        synchronized(books) { books[key] }?.let { return it }
        val archiveUrl = archiveUrls[key] ?: archiveUrlFor(contentId).also { archiveUrls[key] = it }
        return loadBook(key, archiveUrl)
    }

    private suspend fun bookByKey(key: String): EpubBook? {
        synchronized(books) { books[key] }?.let { return it }
        val archiveUrl = archiveUrls[key] ?: return null
        return loadBook(key, archiveUrl)
    }

    private suspend fun loadBook(key: String, archiveUrl: String): EpubBook {
        val directory = try {
            client.zipDirectory(archiveUrl, headers)
        } catch (e: java.util.zip.ZipException) {
            throw IOException("This file isn't an EPUB Silo can stream", e)
        }
        val index = EntryIndex(directory.entries.filter { !it.name.endsWith("/") }.associateBy { it.name })
        val book = parseEpub(key, archiveUrl, index) { readBytes(archiveUrl, it) }
        synchronized(books) { books[key] = book }
        return book
    }

    private suspend fun archiveUrlFor(contentId: String): String {
        val versions = client.get("$api/catalog/items/$contentId/versions", Fetch.XHR).parseAs<VersionsDto>().items
        val version = versions.firstOrNull { it.container.equals("epub", ignoreCase = true) }
            ?: versions.firstOrNull()
            ?: throw IOException("Silo has no file for this book")
        if (version.container != null && !version.container.equals("epub", ignoreCase = true)) {
            throw IOException("Only EPUB is supported (this book is ${version.container})")
        }
        return "$api/ebooks/$contentId/files/${version.fileId}/read"
    }

    private suspend fun readBytes(archiveUrl: String, entry: Entry): ByteArray = client.readZipEntry(archiveUrl, entry, headers).buffer().use { it.readByteArray() }

    private suspend fun readDocument(book: EpubBook, path: String): String? {
        val entry = book.index.find(path) ?: return null
        return try {
            decodeText(readBytes(book.archiveUrl, entry))
        } catch (_: IOException) {
            null
        }
    }

    // Settings
    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        EditTextPreference(screen.context).apply {
            key = PREF_API_KEY
            title = "API key"
            summary = "Created in Silo for the account that owns the libraries"
            setOnBindEditTextListener {
                it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
        }.let(screen::addPreference)

        val profileList = ListPreference(screen.context).apply {
            key = PREF_PROFILE
            title = "Profile"
            summary = "%s"
            entries = arrayOf("Primary profile")
            entryValues = arrayOf("")
            setDefaultValue("")
        }
        screen.addPreference(profileList)
        loadChoices("profiles", null) { items ->
            profileList.entries = (listOf("Primary profile") + items.map { it.second }).toTypedArray()
            profileList.entryValues = (listOf("") + items.map { it.first }).toTypedArray()
        }

        val libraryList = MultiSelectListPreference(screen.context).apply {
            key = PREF_LIBRARIES
            title = "Libraries"
            summary = "Pick one or more. None ticked shows every ebook library"
            entries = emptyArray<CharSequence>()
            entryValues = emptyArray<CharSequence>()
            setDefaultValue(emptySet<String>())
        }
        screen.addPreference(libraryList)
        loadChoices("user/libraries", "ebook") { items ->
            libraryList.entries = items.map { it.second }.toTypedArray()
            libraryList.entryValues = items.map { it.first }.toTypedArray()
        }
    }

    // The choices come from the server, so the lists fill in once they have loaded
    @OptIn(DelicateCoroutinesApi::class)
    private fun loadChoices(path: String, type: String?, onLoaded: (List<Pair<String, String>>) -> Unit) {
        if (baseUrl.isBlank() || apiKey.isEmpty()) return
        GlobalScope.launch(Dispatchers.IO) {
            val items = try {
                parseItems(client.get("$api/$path", Fetch.XHR).parseAs<JsonElement>(), type)
            } catch (_: Exception) {
                return@launch
            }
            if (items.isEmpty()) return@launch
            Handler(Looper.getMainLooper()).post { onLoaded(items) }
        }
    }

    companion object {
        private const val PREF_API_KEY = "api_key"
        private const val PREF_PROFILE = "profile_id"
        private const val PREF_LIBRARIES = "library_ids"
        private const val PAGE_SIZE = 50
        private const val MAX_BOOKS = 4
        private const val MAX_SEARCH_HITS = 200
        private val UNSAFE_KEY = Regex("[^A-Za-z0-9_-]")
        private val SORT_LABELS = arrayOf("Title (A-Z)", "Title (Z-A)", "Newest added", "Oldest added")
        private val SORT_VALUES = arrayOf("title", "-title", "-added_at", "added_at")
    }
}
