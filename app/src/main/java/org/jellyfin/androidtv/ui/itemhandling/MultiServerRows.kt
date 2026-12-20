package org.jellyfin.androidtv.ui.itemhandling

import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.jellyfin.androidtv.data.multiserver.MergeMode
import org.jellyfin.androidtv.data.multiserver.MultiServerRepository
import org.jellyfin.androidtv.data.multiserver.mergeServerItems
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.itemsApi
import org.jellyfin.sdk.api.client.extensions.tvShowsApi
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.ItemFields
import org.jellyfin.sdk.model.api.request.GetLatestMediaRequest
import org.jellyfin.sdk.model.api.request.GetNextUpRequest
import org.jellyfin.sdk.model.api.request.GetResumeItemsRequest
import org.koin.core.context.GlobalContext
import java.util.Collections
import java.util.UUID
import java.util.WeakHashMap

/**
 * Home screen rows that show items from all signed-in servers. Only rows registered here are merged: the same retrieve
 * functions also fill rows on detail and library screens, which stay on the active server.
 */
object MultiServerRows {
	private val adapters = Collections.synchronizedMap(WeakHashMap<ItemRowAdapter, Unit>())

	@JvmStatic
	fun register(adapter: ItemRowAdapter) {
		adapters[adapter] = Unit
	}

	fun isRegistered(adapter: ItemRowAdapter) = adapters.containsKey(adapter)
}

private fun ItemRowAdapter.mergingRepository(): MultiServerRepository? {
	if (!MultiServerRows.isRegistered(this)) return null
	val repository = GlobalContext.getOrNull()?.getOrNull<MultiServerRepository>() ?: return null
	return repository.takeIf { it.isActive }
}

private fun Collection<ItemFields>?.withProviderIds() = orEmpty() + ItemFields.PROVIDER_IDS

/**
 * Fill a registered home row with merged items. Returns false (and does nothing) when the row should be filled the
 * stock way.
 */
private fun ItemRowAdapter.retrieveMerged(
	mode: MergeMode,
	parentId: UUID?,
	limit: Int?,
	fetch: suspend (api: ApiClient, parentId: UUID?) -> List<BaseItemDto>,
	transform: (BaseItemDto) -> BaseRowItem,
): Boolean {
	val repository = mergingRepository() ?: return false

	ProcessLifecycleOwner.get().lifecycleScope.launch {
		runCatching {
			val result = repository.fetchAll(parentId, fetch)
			if (result.results.isEmpty() && result.currentServerError != null) throw result.currentServerError

			val items = mergeServerItems(result.results, repository.preferredServerId(), mode, limit)
			setItems(items = items, transform = { item, _ -> transform(item) })
			if (items.isEmpty()) removeRow()
		}.fold(
			onSuccess = { notifyRetrieveFinished() },
			onFailure = { error -> notifyRetrieveFinished(error as? Exception) }
		)
	}

	return true
}

internal fun ItemRowAdapter.retrieveMergedResumeItems(query: GetResumeItemsRequest): Boolean = retrieveMerged(
	mode = MergeMode.RESUME,
	parentId = query.parentId,
	limit = query.limit,
	fetch = { api, parentId ->
		api.itemsApi.getResumeItems(query.copy(parentId = parentId, fields = query.fields.withProviderIds())).content.items
	},
	transform = { item -> BaseItemDtoBaseRowItem(item, preferParentThumb, isStaticHeight) },
)

internal fun ItemRowAdapter.retrieveMergedNextUpItems(query: GetNextUpRequest): Boolean = query.seriesId == null && retrieveMerged(
	mode = MergeMode.NEXT_UP,
	parentId = query.parentId,
	limit = query.limit,
	fetch = { api, parentId ->
		api.tvShowsApi.getNextUp(query.copy(parentId = parentId, fields = query.fields.withProviderIds())).content.items
	},
	transform = { item -> BaseItemDtoBaseRowItem(item, preferParentThumb, isStaticHeight) },
)

internal fun ItemRowAdapter.retrieveMergedLatestMedia(query: GetLatestMediaRequest): Boolean = retrieveMerged(
	mode = MergeMode.LATEST,
	parentId = query.parentId,
	limit = query.limit,
	fetch = { api, parentId ->
		api.userLibraryApi.getLatestMedia(query.copy(parentId = parentId, fields = query.fields.withProviderIds())).content
	},
	transform = { item ->
		BaseItemDtoBaseRowItem(
			item,
			preferParentThumb,
			isStaticHeight,
			BaseRowItemSelectAction.ShowDetails,
			preferParentThumb,
			showParentTitle = true,
		)
	},
)
