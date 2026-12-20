package org.jellyfin.androidtv.ui.itemhandling

import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.androidtv.data.multiserver.MergeMode
import org.jellyfin.androidtv.data.multiserver.MultiServerRepository
import org.jellyfin.androidtv.data.multiserver.mergeServerItems
import org.jellyfin.androidtv.data.multiserver.mergedLibraryType
import org.jellyfin.androidtv.data.multiserver.sortLibraryItems
import org.jellyfin.androidtv.data.repository.UserViewsRepository
import org.jellyfin.androidtv.ui.navigation.Destination
import org.jellyfin.androidtv.ui.navigation.Destinations
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.userViewsApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.request.GetItemsRequest
import org.koin.core.context.GlobalContext
import java.util.Collections
import java.util.WeakHashMap

/*
 * "My media" and library grids with the libraries of all signed-in servers.
 */
private fun multiServerRepository(): MultiServerRepository? = GlobalContext.getOrNull()?.getOrNull()

/**
 * "My media": one merged tile per collection type that exists on several servers. Returns false (and does nothing)
 * when the row should be filled the stock way.
 */
internal fun ItemRowAdapter.retrieveMergedUserViews(
	api: ApiClient,
	userViewsRepository: UserViewsRepository,
): Boolean {
	val repository = multiServerRepository()?.takeIf { it.isActive } ?: return false

	ProcessLifecycleOwner.get().lifecycleScope.launch {
		runCatching {
			val views = withContext(Dispatchers.IO) { api.userViewsApi.getUserViews().content.items }
				.filter { userViewsRepository.isSupported(it.collectionType) }
			val tiles = repository.mergedLibraryTiles(views)

			setItems(items = tiles, transform = { item, _ -> BaseItemDtoBaseRowItem(item, staticHeight = true) })
			if (tiles.isEmpty()) removeRow()
		}.fold(
			onSuccess = { notifyRetrieveFinished() },
			onFailure = { error -> notifyRetrieveFinished(error as? Exception) }
		)
	}

	return true
}

/**
 * Merged library tiles always open the grid: the smart screens query a single library.
 */
fun mergedLibraryDestination(item: BaseItemDto): Destination.Fragment? =
	if (mergedLibraryType(item.id) != null) Destinations.libraryBrowser(item, null) else null

private data class MergedLibraryCache(val query: GetItemsRequest, val items: List<BaseItemDto>)

private val mergedLibraryCache = Collections.synchronizedMap(WeakHashMap<ItemRowAdapter, MergedLibraryCache>())

/**
 * Fill a library grid of a merged library tile: all items of that collection type from every server, de-duplicated
 * and sorted like the stock grid, served page by page from memory. Returns false for any other grid.
 */
internal fun ItemRowAdapter.retrieveMergedItems(query: GetItemsRequest, startIndex: Int, batchSize: Int): Boolean {
	val collectionType = mergedLibraryType(query.parentId) ?: return false
	// A merged grid stays merged even when the feature was turned off meanwhile: its id only exists here
	val repository = multiServerRepository() ?: return false
	val key = query.copy(startIndex = null, limit = null)

	ProcessLifecycleOwner.get().lifecycleScope.launch {
		runCatching {
			val cached = mergedLibraryCache[this@retrieveMergedItems]?.takeIf { startIndex > 0 && it.query == key }
			val items = cached?.items ?: run {
				val result = repository.fetchLibrary(collectionType, key.copy(parentId = null))
				if (result.results.isEmpty() && result.currentServerError != null) throw result.currentServerError

				val merged = mergeServerItems(result.results, repository.preferredServerId(), MergeMode.LIBRARY)
				sortLibraryItems(merged, key.sortBy, key.sortOrder)
					.also { mergedLibraryCache[this@retrieveMergedItems] = MergedLibraryCache(key, it) }
			}

			val page = items.drop(startIndex).let { if (batchSize > 0) it.take(batchSize) else it }
			totalItems = items.size
			setItems(items = page, transform = { item, _ -> BaseItemDtoBaseRowItem(item, preferParentThumb, isStaticHeight) })
			if (itemsLoaded == 0) removeRow()
		}.fold(
			onSuccess = { notifyRetrieveFinished() },
			onFailure = { error -> notifyRetrieveFinished(error as? Exception) }
		)
	}

	return true
}
