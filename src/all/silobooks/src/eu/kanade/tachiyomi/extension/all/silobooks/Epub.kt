package eu.kanade.tachiyomi.extension.all.silobooks

import eu.kanade.tachiyomi.source.text.TextSearchHit
import keiyoushi.zip.Entry
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.IOException
import java.nio.charset.Charset
import kotlin.coroutines.cancellation.CancellationException

// The only origin Hyoukan intercepts for archive resources; every resource request on it
// is handed to TextResourceSource.openResource().
internal const val ARCHIVE_ORIGIN = "https://book.internal/"

internal class SpineItem(val path: String, val title: String?)

internal class TocNode(val label: String, val href: String, val children: List<TocNode>)

internal class EntryIndex(private val entries: Map<String, Entry>) {
    private val lower: Map<String, Entry> by lazy { entries.entries.associate { it.key.lowercase() to it.value } }

    fun find(path: String): Entry? {
        val normalized = normalizePath(path)
        val decoded = percentDecode(normalized)
        return entries[normalized] ?: entries[decoded] ?: lower[decoded.lowercase()]
        
    }
}

internal class EpubBook(
    val key: String,
    val archiveUrl: String,
    val index: EntryIndex,
    val spine: List<SpineItem>,
    val toc: List<TocNode>,
)

private class ManifestItem(val path: String, val type: String, val properties: String)

internal suspend fun parseEpub(key: String, archiveUrl: String, index: EntryIndex, read: suspend (Entry) -> ByteArray): EpubBook {
    suspend fun text(path: String): String? = index.find(path)?.let { decodeText(read(it)) }

    text("META-INF/encryption.xml")?.let { if (usesDrm(it)) throw IOException("This book is DRM-protected and can't be read") }

    val container = text("META-INF/container.xml") ?: throw IOException("Not an EPUB (META-INF/container.xml is missing)")
    val opfPath = xml(container).all("rootfile").firstOrNull()?.attr("full-path")
        ?.takeIf { it.isNotBlank() }
        ?.let { normalizePath(percentDecode(it)) }
        ?: throw IOException("Not an EPUB (no package document)")
    val opf = xml(text(opfPath) ?: throw IOException("EPUB package document $opfPath is missing"))
    val opfDir = opfPath.substringBeforeLast('/', "")

    val manifest = LinkedHashMap<String, ManifestItem>()
    for (item in opf.all("item")) {
        val id = item.attr("id")
        val href = item.attr("href")
        if (id.isEmpty() || href.isEmpty()) continue
        manifest[id] = ManifestItem(resolvePath(opfDir, href), item.attr("media-type"), item.attr("properties"))
    }

    fun isDocument(item: ManifestItem) = item.type.contains("html", ignoreCase = true) ||
        item.type.equals("application/xml", ignoreCase = true) ||
        (item.type.isEmpty() && item.path.substringAfterLast('.').lowercase() in setOf("xhtml", "html", "htm"))

    val spineElement = opf.all("spine").firstOrNull()
    val refs = spineElement?.children().orEmpty().filter { it.local().equals("itemref", ignoreCase = true) }
    val documents = refs.mapNotNull { ref ->
        manifest[ref.attr("idref")]?.takeIf { isDocument(it) }?.let { it to ref.attr("linear") }
    }
    val chosen = documents.filter { !it.second.equals("no", ignoreCase = true) }.ifEmpty { documents }

    val toc = try {
        readToc(manifest, spineElement?.attr("toc").orEmpty()) { text(it) }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }

    val titles = HashMap<String, String>()
    fun collect(nodes: List<TocNode>) {
        for (node in nodes) {
            val path = node.href.substringBefore('#')
            if (path.isNotEmpty() && node.label.isNotBlank()) titles.putIfAbsent(path, node.label)
            collect(node.children)
        }
    }
    collect(toc)

    val spine = chosen.map { (item, _) -> SpineItem(item.path, titles[item.path]) }
    if (spine.isEmpty()) throw IOException("This EPUB has no readable chapters")
    return EpubBook(key, archiveUrl, index, spine, toc)
}

private suspend fun readToc(
    manifest: Map<String, ManifestItem>,
    ncxId: String,
    text: suspend (String) -> String?,
): List<TocNode> {
    val nav = manifest.values.firstOrNull { item -> item.properties.split(' ').any { it == "nav" } }
    if (nav != null) {
        val doc = Jsoup.parse(text(nav.path) ?: return emptyList())
        val element = doc.select("nav").firstOrNull { it.attr("epub:type").split(' ').contains("toc") }
            ?: doc.selectFirst("nav")
        val list = element?.selectFirst("ol")
        if (list != null) {
            val dir = nav.path.substringBeforeLast('/', "")
            val nodes = navList(list, dir)
            if (nodes.isNotEmpty()) return nodes
        }
    }
    val ncx = manifest[ncxId] ?: manifest.values.firstOrNull { it.type == "application/x-dtbncx+xml" } ?: return emptyList()
    val map = xml(text(ncx.path) ?: return emptyList()).all("navMap").firstOrNull() ?: return emptyList()
    return ncxPoints(map, ncx.path.substringBeforeLast('/', ""))
}

private fun navList(list: Element, dir: String): List<TocNode> = list.children()
    .filter { it.tagName() == "li" }
    .mapNotNull { li ->
        val head = li.children().firstOrNull { it.tagName() == "a" || it.tagName() == "span" }
        val label = head?.text()?.trim().orEmpty()
        val href = head?.takeIf { it.tagName() == "a" }?.attr("href")?.let { resolveWithFragment(dir, it) }.orEmpty()
        val children = li.children().firstOrNull { it.tagName() == "ol" }?.let { navList(it, dir) }.orEmpty()
        if (label.isEmpty() && children.isEmpty()) {
            null
        } else {
            TocNode(label.ifEmpty { "…" }, href.ifEmpty { children.firstOrNull()?.href.orEmpty() }, children)
        }
    }

private fun ncxPoints(parent: Element, dir: String): List<TocNode> = parent.children()
    .filter { it.local().equals("navPoint", ignoreCase = true) }
    .map { point ->
        val label = point.child("navLabel")?.text()?.trim().orEmpty()
        val src = point.child("content")?.attr("src").orEmpty()
        TocNode(label.ifEmpty { "…" }, resolveWithFragment(dir, src), ncxPoints(point, dir))
    }

private fun usesDrm(encryption: String): Boolean = xml(encryption).all("EncryptionMethod").any {
    val algorithm = it.attr("Algorithm")
    !(
        algorithm.contains("idpf.org/2008/embedding") ||
            algorithm.contains("idpf.org/2007/embed") ||
            algorithm.contains("ns.adobe.com/pdf/enc#RC")
        )
}

private fun xml(text: String): Element = Jsoup.parse(text, "", Parser.xmlParser())

private fun Element.local(): String = tagName().substringAfter(':')

private fun Element.all(name: String): List<Element> = getAllElements().filter { it.local().equals(name, ignoreCase = true) }

private fun Element.child(name: String): Element? = children().firstOrNull { it.local().equals(name, ignoreCase = true) }

// ----- paths -----

internal fun normalizePath(path: String): String {
    val out = ArrayList<String>()
    for (part in path.split('/')) {
        when (part) {
            "", "." -> {}
            ".." -> if (out.isNotEmpty()) out.removeAt(out.size - 1)
            else -> out.add(part)
        }
    }
    return out.joinToString("/")
}

internal fun percentDecode(value: String): String {
    if (!value.contains('%')) return value
    val bytes = java.io.ByteArrayOutputStream()
    var i = 0
    while (i < value.length) {
        val c = value[i]
        val hex = if (c == '%' && i + 2 < value.length) value.substring(i + 1, i + 3).toIntOrNull(16) else null
        if (hex != null) {
            bytes.write(hex)
            i += 3
        } else {
            bytes.write(c.toString().toByteArray(Charsets.UTF_8))
            i++
        }
    }
    return bytes.toString("UTF-8")
}

internal fun resolvePath(dir: String, href: String): String {
    val clean = href.substringBefore('#').substringBefore('?')
    val decoded = percentDecode(clean)
    return normalizePath(
        if (decoded.startsWith("/")) {
            decoded
        } else if (dir.isEmpty()) {
            decoded
        } else {
            "$dir/$decoded"
        },
    )
}

private fun resolveWithFragment(dir: String, href: String): String {
    if (href.isBlank() || href.startsWith("#") || href.contains("://")) return ""
    val path = resolvePath(dir, href)
    val fragment = href.substringAfter('#', "")
    return if (fragment.isEmpty()) path else "$path#$fragment"
}

// ----- text -----

private val ENCODING = Regex("""(?:encoding|charset)\s*=\s*["']?([A-Za-z0-9_\-:.]+)""", RegexOption.IGNORE_CASE)

internal fun decodeText(bytes: ByteArray): String {
    if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
        return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
    }
    if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
        return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
    }
    if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
        return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
    }
    val head = String(bytes, 0, minOf(bytes.size, 1024), Charsets.ISO_8859_1)
    val charset = ENCODING.find(head)?.groupValues?.get(1)?.let { runCatching { Charset.forName(it) }.getOrNull() }
    return String(bytes, charset ?: Charsets.UTF_8)
}

private val HIDDEN_BLOCKS = Regex("""<(script|style|head)\b[^>]*>.*?</\1>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val TAGS = Regex("""<[^>]*>""")
private val WHITESPACE = Regex("""\s+""")
private val ENTITIES = mapOf("&nbsp;" to " ", "&amp;" to "&", "&lt;" to "<", "&gt;" to ">", "&quot;" to "\"", "&#39;" to "'", "&apos;" to "'")

internal fun plainTextOf(markup: String): String {
    var text = markup.replace(HIDDEN_BLOCKS, " ").replace(TAGS, " ")
    for ((entity, replacement) in ENTITIES) text = text.replace(entity, replacement)
    return text.replace(WHITESPACE, " ").trim()
}

internal fun findHits(plain: String, query: String, pageIndex: Int, limit: Int = 50): List<TextSearchHit> {
    val hits = ArrayList<TextSearchHit>()
    var from = 0
    while (hits.size < limit) {
        val at = plain.indexOf(query, from, ignoreCase = true)
        if (at < 0) break
        val start = maxOf(0, at - 40)
        val end = minOf(plain.length, at + query.length + 40)
        hits += TextSearchHit(
            pageIndex = pageIndex,
            snippet = plain.substring(start, end),
            matchOffset = at - start,
            documentOffset = at,
            documentLength = plain.length,
        )
        from = at + query.length
    }
    return hits
}
