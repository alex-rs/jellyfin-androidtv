package org.jellyfin.androidtv.data.multiserver

import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.CollectionType
import org.jellyfin.sdk.model.api.ImageType
import org.jellyfin.sdk.model.api.ItemSortBy
import org.jellyfin.sdk.model.api.SortOrder
import java.util.UUID

/**
 * Collection types that get one merged library tile across servers.
 */
val mergedLibraryTypes = listOf(CollectionType.MOVIES, CollectionType.TVSHOWS, CollectionType.MUSIC)

/**
 * The id of the merged library tile of [collectionType]. Fixed per type, so it also works as display preferences id.
 */
fun mergedLibraryId(collectionType: CollectionType): UUID =
	UUID.nameUUIDFromBytes("merged-library:${collectionType.serialName}".toByteArray())

/**
 * The collection type of a merged library tile id, or null for any other id.
 */
fun mergedLibraryType(id: UUID?): CollectionType? = id?.let { mergedLibraryTypes.firstOrNull { type -> mergedLibraryId(type) == id } }

/**
 * The "My media" tiles: the active server's [currentViews], where every collection type of [mergedLibraryTypes] that
 * also exists in [otherViews] (libraries of the other servers) becomes one merged tile in place of the first library of
 * that type. Types that only exist on other servers get a merged tile at the end. Other types stay as they are.
 */
fun mergeLibraryTiles(currentViews: List<BaseItemDto>, otherViews: List<BaseItemDto>): List<BaseItemDto> {
	val otherTypes = otherViews.mapNotNull { it.collectionType }.toSet()
	val merged = mergedLibraryTypes.filter { it in otherTypes }.toSet()
	if (merged.isEmpty()) return currentViews

	val tiles = mutableListOf<BaseItemDto>()
	val added = mutableSetOf<CollectionType>()
	for (view in currentViews) {
		val type = view.collectionType
		when {
			type !in merged -> tiles.add(view)
			added.add(type!!) -> tiles.add(mergedLibraryTile(type, view))
		}
	}

	for (type in merged - added) {
		tiles.add(mergedLibraryTile(type, otherViews.first { it.collectionType == type }))
	}

	return tiles
}

/**
 * A merged tile has no artwork of its own (its id exists on no server), so it borrows the picture of the library it
 * stands in for, as a parent image on that library's server.
 */
private fun mergedLibraryTile(collectionType: CollectionType, source: BaseItemDto): BaseItemDto {
	val id = mergedLibraryId(collectionType)
	val tag = source.imageTags?.get(ImageType.PRIMARY)
	return BaseItemDto(
		id = id,
		type = BaseItemKind.COLLECTION_FOLDER,
		name = source.name,
		collectionType = collectionType,
		isFolder = true,
		displayPreferencesId = id.toString().replace("-", ""),
		serverId = source.serverId,
		parentPrimaryImageItemId = tag?.let { source.id },
		parentPrimaryImageTag = tag,
		primaryImageAspectRatio = source.primaryImageAspectRatio,
	)
}

/**
 * Sort merged library items like the server would for [sortBy] (the first entry decides) and [sortOrder]. Items without
 * a value go last; ties are sorted by name.
 */
fun sortLibraryItems(
	items: List<BaseItemDto>,
	sortBy: Collection<ItemSortBy>?,
	sortOrder: Collection<SortOrder>?,
): List<BaseItemDto> {
	val descending = sortOrder?.firstOrNull() == SortOrder.DESCENDING
	val byName = compareBy<BaseItemDto> { sortTitle(it) }

	val selector = sortBy?.firstOrNull()?.let { librarySortKeys[it] }

	if (selector == null) return items.sortedWith(if (descending) byName.reversed() else byName)

	val (withValue, withoutValue) = items.partition { selector(it) != null }
	@Suppress("UNCHECKED_CAST")
	val byValue = compareBy<BaseItemDto> { selector(it) as Comparable<Any> }
	val ordered = withValue.sortedWith((if (descending) byValue.reversed() else byValue).then(byName))
	return ordered + withoutValue.sortedWith(byName)
}

private val librarySortKeys: Map<ItemSortBy, (BaseItemDto) -> Comparable<*>?> = mapOf(
	ItemSortBy.DATE_CREATED to { item -> item.dateCreated },
	ItemSortBy.PREMIERE_DATE to { item -> item.premiereDate },
	ItemSortBy.OFFICIAL_RATING to { item -> item.officialRating },
	ItemSortBy.COMMUNITY_RATING to { item -> item.communityRating },
	ItemSortBy.CRITIC_RATING to { item -> item.criticRating },
	ItemSortBy.DATE_PLAYED to { item -> item.userData?.lastPlayedDate },
	ItemSortBy.SERIES_DATE_PLAYED to { item -> item.userData?.lastPlayedDate },
	ItemSortBy.DATE_LAST_CONTENT_ADDED to { item -> item.dateLastMediaAdded ?: item.dateCreated },
	ItemSortBy.RUNTIME to { item -> item.runTimeTicks },
	ItemSortBy.PRODUCTION_YEAR to { item -> item.productionYear },
)

private fun sortTitle(item: BaseItemDto): String = (item.sortName ?: item.name).orEmpty().lowercase()
