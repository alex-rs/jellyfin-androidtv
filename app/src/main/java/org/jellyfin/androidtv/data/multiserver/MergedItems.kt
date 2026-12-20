package org.jellyfin.androidtv.data.multiserver

import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.CollectionType
import java.text.Normalizer
import java.time.LocalDateTime
import java.util.UUID

/**
 * Items one server returned for a row, in the order the server returned them.
 */
data class ServerItems(
	val serverId: UUID,
	val items: List<BaseItemDto>,
)

/**
 * The kind of row being merged. It decides which copy of a duplicate wins and how the merged row is ordered.
 */
enum class MergeMode {
	/** Continue watching: newest played first. */
	RESUME,

	/** Next up: one episode per series, the copy furthest along wins. */
	NEXT_UP,

	/** Recently added: newest added first. */
	LATEST,

	/** Library grid: the order of the input is kept, sort with [sortLibraryItems] afterwards. */
	LIBRARY,
}

private val providerKeys = listOf("Tmdb", "Imdb", "Tvdb")

/**
 * Merge the items several servers returned for the same row into one list.
 *
 * - Copies of the same item (see [isSameItem]) are shown once. Items are never merged with items from the same server.
 * - The copy on [preferredServerId] wins, unless another copy has a newer `UserData.LastPlayedDate`: then that copy
 *   wins as a whole, so its resume position and played state are shown and it opens on the server it was watched on.
 * - In [MergeMode.NEXT_UP] there is one episode per series and the copy furthest along (season, episode) wins.
 * - Every returned item has its `serverId` set to the server it came from.
 */
fun mergeServerItems(
	results: List<ServerItems>,
	preferredServerId: UUID?,
	mode: MergeMode,
	limit: Int? = null,
): List<BaseItemDto> {
	val serverOrder = results.map { it.serverId }.distinct()
		.sortedBy { if (it == preferredServerId) 0 else 1 }
	val priority = serverOrder.withIndex().associate { (index, id) -> id to index }

	val candidates = results
		.flatMap { result ->
			result.items.mapIndexed { rank, item ->
				Candidate(result.serverId, priority.getValue(result.serverId), rank, item.copy(serverId = result.serverId.toString()))
			}
		}
		.sortedWith(compareBy<Candidate> { it.priority }.thenBy { it.rank })

	val groups = mutableListOf<MutableList<Candidate>>()
	for (candidate in candidates) {
		val group = groups.firstOrNull { group ->
			group.none { it.serverId == candidate.serverId } && group.any { isDuplicate(it.item, candidate.item, mode) }
		}
		if (group != null) group.add(candidate)
		else groups.add(mutableListOf(candidate))
	}

	val winners = groups.map { group -> group to pickWinner(group, mode) }
	val ordered = when (mode) {
		MergeMode.RESUME -> winners.sortedWith(compareByDescending(nullsFirst()) { (_, winner) -> winner.item.userData?.lastPlayedDate })
		MergeMode.LATEST -> winners.sortedWith(compareByDescending(nullsFirst()) { (_, winner) -> winner.item.dateCreated })
		MergeMode.LIBRARY -> winners
		MergeMode.NEXT_UP -> winners.sortedWith(
			compareBy<Pair<List<Candidate>, Candidate>> { (group, _) -> group.minOf { it.rank } }
				.thenBy { (group, _) -> group.minOf { it.priority } }
		)
	}

	val items = ordered.map { (_, winner) -> winner.item }
	return if (limit != null && limit > 0) items.take(limit) else items
}

private data class Candidate(
	val serverId: UUID,
	val priority: Int,
	val rank: Int,
	val item: BaseItemDto,
)

private fun isDuplicate(a: BaseItemDto, b: BaseItemDto, mode: MergeMode): Boolean =
	if (mode == MergeMode.NEXT_UP && a.type == BaseItemKind.EPISODE && b.type == BaseItemKind.EPISODE) isSameSeries(a, b)
	else isSameItem(a, b)

private fun pickWinner(group: List<Candidate>, mode: MergeMode): Candidate {
	// Group members are in priority order, the first one is the preferred copy
	var winner = group.first()
	for (candidate in group.drop(1)) {
		val better = when (mode) {
			MergeMode.NEXT_UP -> episodeOrder(candidate.item) > episodeOrder(winner.item)
			else -> isNewer(candidate.item.userData?.lastPlayedDate, winner.item.userData?.lastPlayedDate)
		}
		if (better) winner = candidate
	}
	return winner
}

private fun isNewer(candidate: LocalDateTime?, current: LocalDateTime?) = when {
	candidate == null -> false
	current == null -> true
	else -> candidate.isAfter(current)
}

private fun episodeOrder(item: BaseItemDto): Long =
	(item.parentIndexNumber ?: 0).toLong() * EPISODES_PER_SEASON + (item.indexNumber ?: 0)

private const val EPISODES_PER_SEASON = 100_000L

/**
 * Whether two items are copies of the same movie, series, episode etc. on different servers.
 *
 * Provider ids (Tmdb, Imdb, Tvdb) decide when both items have at least one of the same kind: any equal id is a match.
 * Without a shared provider, episodes match on series name + season + episode number, other items on name + production
 * year (both required).
 */
fun isSameItem(a: BaseItemDto, b: BaseItemDto): Boolean {
	if (a.type != b.type) return false

	val aIds = a.normalizedProviderIds()
	val bIds = b.normalizedProviderIds()
	val shared = aIds.keys intersect bIds.keys
	if (shared.isNotEmpty()) return shared.any { aIds[it] == bIds[it] }

	return when (a.type) {
		BaseItemKind.EPISODE -> {
			val series = normalizeTitle(a.seriesName)
			series.isNotEmpty() && series == normalizeTitle(b.seriesName) &&
				a.parentIndexNumber != null && a.parentIndexNumber == b.parentIndexNumber &&
				a.indexNumber != null && a.indexNumber == b.indexNumber
		}

		else -> {
			val name = normalizeTitle(a.name)
			name.isNotEmpty() && name == normalizeTitle(b.name) &&
				a.productionYear != null && a.productionYear == b.productionYear
		}
	}
}

/**
 * Whether two episodes belong to the same series. Episodes do not carry the series' provider ids, so this compares
 * the normalised series name.
 */
fun isSameSeries(a: BaseItemDto, b: BaseItemDto): Boolean {
	val series = normalizeTitle(a.seriesName)
	return series.isNotEmpty() && series == normalizeTitle(b.seriesName)
}

private fun BaseItemDto.normalizedProviderIds(): Map<String, String> {
	val ids = providerIds ?: return emptyMap()
	return buildMap {
		for (key in providerKeys) {
			val value = ids.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value
				?.trim()?.lowercase()
			if (!value.isNullOrEmpty()) put(key, value)
		}
	}
}

private val combiningMarks = Regex("\\p{Mn}+")
private val nonAlphanumeric = Regex("[^\\p{L}\\p{N}]+")

/**
 * Lowercase, without accents and punctuation, single spaces. "Amélie (Le Fabuleux…)" -> "amelie le fabuleux".
 */
fun normalizeTitle(title: String?): String {
	if (title.isNullOrBlank()) return ""
	val decomposed = Normalizer.normalize(title.lowercase().replace('đ', 'd'), Normalizer.Form.NFD)
	return decomposed
		.replace(combiningMarks, "")
		.replace(nonAlphanumeric, " ")
		.trim()
}

/**
 * The same library on several servers. [views] maps server id to that server's library view.
 */
data class LibraryGroup(
	val collectionType: CollectionType?,
	val views: Map<UUID, BaseItemDto>,
)

/**
 * Group the library views of several servers: libraries with the same collection type and normalised name are the
 * same library. Libraries left alone after that are paired when each server has exactly one unpaired library of that
 * collection type ("Movies" and "Films"). [viewsByServer] is in server priority order, which is kept for the groups.
 */
fun groupLibraries(viewsByServer: Map<UUID, List<BaseItemDto>>): List<LibraryGroup> {
	val groups = mutableListOf<MutableMap<UUID, BaseItemDto>>()
	val groupKeys = mutableListOf<Pair<CollectionType?, String>>()

	for ((serverId, views) in viewsByServer) {
		for (view in views) {
			val key = view.collectionType to normalizeTitle(view.name)
			val index = groupKeys.indices.firstOrNull { groupKeys[it] == key && serverId !in groups[it] }
			if (index != null) {
				groups[index][serverId] = view
			} else {
				groups.add(linkedMapOf(serverId to view))
				groupKeys.add(key)
			}
		}
	}

	// Pair single-server leftovers of the same collection type when that is unambiguous
	val singles = groups.withIndex().filter { it.value.size == 1 && groupKeys[it.index].first != null }
	val merged = mutableSetOf<Int>()
	for (sameType in singles.groupBy { groupKeys[it.index].first }.values) {
		val servers = sameType.map { it.value.keys.single() }
		if (sameType.size < 2 || servers.distinct().size != servers.size) continue

		val target = sameType.first()
		for (other in sameType.drop(1)) {
			target.value.putAll(other.value)
			merged.add(other.index)
		}
	}

	return groups
		.filterIndexed { index, _ -> index !in merged }
		.map { views -> LibraryGroup(views.values.first().collectionType, views.toMap()) }
}
