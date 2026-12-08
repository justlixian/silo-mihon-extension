package eu.kanade.tachiyomi.extension.all.silobooks

import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
class CatalogDto(
    val items: List<ItemDto>,
    val page: PageDto? = null,
)

@Serializable
class PageDto(
    @SerialName("has_more") val hasMore: Boolean = false,
    @SerialName("next_cursor") val nextCursor: String? = null,
)

@Serializable
class AuthorDto(val name: String)

@Serializable
class ItemDto(
    @SerialName("content_id") private val contentId: String,
    private val title: String,
    private val overview: String? = null,
    private val genres: List<String> = emptyList(),
    private val authors: List<AuthorDto> = emptyList(),
    private val studios: List<String> = emptyList(),
    @SerialName("poster_url") private val posterUrl: String? = null,
) {
    fun toSManga(baseUrl: String) = SManga.create().apply {
        url = contentId
        title = this@ItemDto.title
        thumbnail_url = posterUrl?.let { if (it.startsWith("http")) it else baseUrl + it }
        description = overview
        genre = genres.joinToString().ifEmpty { null }
        author = authors.joinToString { it.name }.ifEmpty { studios.joinToString().ifEmpty { null } }
        status = SManga.COMPLETED
    }
}

@Serializable
class VersionsDto(val items: List<VersionDto>)

@Serializable
class VersionDto(
    @SerialName("file_id") val fileId: String,
    val container: String? = null,
)

@Serializable
class ProfilesDto(val items: List<ProfileDto>)

@Serializable
class ProfileDto(
    val id: String,
    @SerialName("is_primary") val isPrimary: Boolean = false,
)
