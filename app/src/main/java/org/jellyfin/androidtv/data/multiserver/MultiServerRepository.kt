package org.jellyfin.androidtv.data.multiserver

import android.content.Context
import android.content.Intent
import android.widget.Toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.auth.repository.SessionRepository
import org.jellyfin.androidtv.auth.repository.UserRepository
import org.jellyfin.androidtv.auth.store.AuthenticationStore
import org.jellyfin.androidtv.data.repository.ItemRepository
import org.jellyfin.androidtv.ui.startup.StartupActivity
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.itemsApi
import org.jellyfin.sdk.api.client.extensions.userViewsApi
import org.jellyfin.sdk.model.api.ItemFields
import org.jellyfin.sdk.model.api.request.GetItemsRequest
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.CollectionType
import org.jellyfin.sdk.model.serializer.toUUIDOrNull
import timber.log.Timber
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * A signed-in server, other than the active one, whose items are shown on the home screen.
 */
data class OtherServer(
	val id: UUID,
	val name: String,
	val userId: UUID,
	val api: ApiClient,
)

/**
 * Items of one row from all servers that answered in time. [currentServerError] is set when the active server failed.
 */
data class MultiServerResult(
	val results: List<ServerItems>,
	val currentServerError: Throwable?,
)

/**
 * Shows items from all signed-in servers on the home screen.
 *
 * Every stored server with a signed-in user takes part, unless it is excluded in the settings. Each server is used with
 * one user only: the most recently used signed-in user there (see [selectSignedInOtherServers]), never a mix of users. Each
 * other server gets its own [ApiClient] with the stored access token and the same per-user device id the session would
 * use, so the server sees the same device as when the app switches to it.
 *
 * A server that fails or does not answer in time is left out for [DOWN_FOR], so an unreachable server costs one
 * timeout per period instead of one per row.
 *
 * The rest of the app keeps working on the active session only: an item from another server is opened by switching the
 * session to its server (see [openOnItsServer]).
 */
// One place that knows the servers, their clients and libraries, so the hooks in the app stay small
@Suppress("TooManyFunctions")
class MultiServerRepository(
	private val api: ApiClient,
	private val authenticationStore: AuthenticationStore,
	private val sessionRepository: SessionRepository,
	private val userRepository: UserRepository,
	private val preferences: MultiServerPreferences,
	private val createClient: (address: String, accessToken: String, userId: UUID) -> ApiClient,
) {
	private data class ClientKey(val address: String, val accessToken: String, val userId: UUID)
	private data class CachedClient(val key: ClientKey, val api: ApiClient)
	private data class CachedViews(val views: List<BaseItemDto>, val until: Long)

	private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
	private val clients = ConcurrentHashMap<UUID, CachedClient>()
	private val viewCache = ConcurrentHashMap<Pair<UUID, UUID>, CachedViews>()
	private val downUntil = ConcurrentHashMap<UUID, Long>()

	private val _settingsChanged = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

	/**
	 * Emits when a setting changed, so shown rows can reload.
	 */
	val settingsChanged: SharedFlow<Unit> = _settingsChanged.asSharedFlow()

	fun onSettingsChanged() {
		_settingsChanged.tryEmit(Unit)
	}

	val currentServerId: UUID? get() = sessionRepository.currentSession.value?.serverId

	/**
	 * Names of all stored servers by id.
	 */
	fun serverNames(): Map<UUID, String> = authenticationStore.getServers().mapValues { (_, server) -> server.name }

	/**
	 * Whether [id] is a library of [serverId] that was loaded before.
	 */
	fun isLibraryOf(serverId: UUID, id: UUID?): Boolean =
		viewCache.any { (key, cached) -> key.first == serverId && cached.views.any { it.id == id } }

	/**
	 * Whether [id] is a library of another server that was loaded before (used for rows of libraries that only exist
	 * elsewhere).
	 */
	fun isOtherServerLibrary(id: UUID?): Boolean {
		if (id == null) return false
		val currentServerId = currentServerId
		return viewCache.any { (key, cached) -> key.first != currentServerId && cached.views.any { it.id == id } }
	}

	val enabled: Boolean get() = preferences[MultiServerPreferences.mergeEnabled]

	/**
	 * All other servers with a signed-in user, including excluded ones, for the settings.
	 */
	fun signedInOtherServers(): List<SignedInServer> {
		val currentServerId = currentServerId ?: return emptyList()
		if (userRepository.currentUser.value == null) return emptyList()
		return selectSignedInOtherServers(authenticationStore.getServers(), currentServerId)
	}

	val excludedServerIds: Set<UUID> get() = parseServerIds(preferences[MultiServerPreferences.excludedServerIds])

	/**
	 * Other servers to show items from, reachable or not. Empty when the feature is off or there is no session.
	 */
	fun otherServers(): List<OtherServer> {
		if (!enabled) return emptyList()
		val excluded = excludedServerIds

		return signedInOtherServers()
			.filter { it.id !in excluded }
			.map { server ->
				OtherServer(server.id, server.name, server.userId, client(server.id, server.address, server.accessToken, server.userId))
			}
	}

	private fun reachableOtherServers(): List<OtherServer> {
		val now = System.currentTimeMillis()
		return otherServers().filter { (downUntil[it.id] ?: 0) <= now }
	}

	private fun markDown(server: OtherServer, error: Throwable) {
		// Cancellation by the caller (screen closed) says nothing about the server
		if (error is CancellationException && error !is TimeoutCancellationException) return

		Timber.w(error, "Server ${server.id} failed or did not answer in time, leaving it out for $DOWN_FOR")
		downUntil[server.id] = System.currentTimeMillis() + DOWN_FOR.inWholeMilliseconds
	}

	/**
	 * Whether rows are merged right now: the feature is on and there is at least one other server.
	 */
	val isActive: Boolean get() = otherServers().isNotEmpty()

	/**
	 * The other server [item] belongs to, or null when it belongs to the active server (or is unknown).
	 */
	fun otherServerOf(item: BaseItemDto?): OtherServer? {
		val serverId = item?.serverId?.toUUIDOrNull() ?: return null
		if (serverId == currentServerId) return null
		return otherServers().firstOrNull { it.id == serverId }
	}

	/**
	 * The server whose copy wins duplicates. Defaults to the active server the first time it is needed, and is then
	 * kept, so it does not change when opening an item switches the active server.
	 */
	fun preferredServerId(): UUID? {
		val stored = preferences[MultiServerPreferences.preferredServerId].toUUIDOrNull()
		if (stored != null) return stored

		val current = currentServerId ?: return null
		preferences[MultiServerPreferences.preferredServerId] = current.toString()
		return current
	}

	/**
	 * The active server and the other servers, for picking the preferred server.
	 */
	fun signedInServers(): List<Pair<UUID, String>> {
		val currentServerId = currentServerId ?: return emptyList()
		val current = authenticationStore.getServer(currentServerId)?.name ?: return emptyList()
		return listOf(currentServerId to current) + otherServers().map { it.id to it.name }
	}

	/**
	 * Run [fetch] on the active server and all reachable other servers in parallel. [parentId] is a library of any
	 * server: it is mapped to the same library on each server, and servers without that library are skipped. Other
	 * servers that fail or do not answer within [OTHER_SERVER_TIMEOUT] are left out.
	 */
	suspend fun fetchAll(
		parentId: UUID?,
		fetch: suspend (api: ApiClient, parentId: UUID?) -> List<BaseItemDto>,
	): MultiServerResult = withContext(Dispatchers.IO) {
		val currentServerId = currentServerId
			?: return@withContext MultiServerResult(emptyList(), IllegalStateException("No session"))
		val others = reachableOtherServers()
		val parents = parentId?.let { libraryParents(it, others) }

		supervisorScope {
			val current = async {
				val currentParent = if (parents == null) parentId else parents[currentServerId]
				if (parentId != null && currentParent == null) Result.success(emptyList())
				else runCatching { fetch(api, currentParent) }
			}

			val other = others.map { server ->
				async {
					val serverParent = parents?.get(server.id)
					if (parentId != null && serverParent == null) return@async null

					runCatching { withTimeout(OTHER_SERVER_TIMEOUT) { fetch(server.api, serverParent) } }
						.onFailure { error -> markDown(server, error) }
						.getOrNull()
						?.let { ServerItems(server.id, it) }
				}
			}

			val currentResult = current.await()
			MultiServerResult(
				results = listOfNotNull(currentResult.getOrNull()?.let { ServerItems(currentServerId, it) }) +
					other.awaitAll().filterNotNull(),
				currentServerError = currentResult.exceptionOrNull(),
			)
		}
	}

	/**
	 * The libraries to show "latest" rows for: [currentViews] plus libraries that only exist on other servers.
	 *
	 * Never waits for the network: it uses the libraries loaded before (even if outdated) and refreshes them in the
	 * background, so libraries that only exist elsewhere show up from the next home screen load on.
	 */
	fun latestRowViews(currentViews: Collection<BaseItemDto>): Collection<BaseItemDto> {
		val others = otherServers()
		val currentServerId = currentServerId
		val currentUserId = sessionRepository.currentSession.value?.userId
		if (others.isEmpty() || currentServerId == null || currentUserId == null) return currentViews

		scope.launch {
			runCatching { libraryGroups(reachableOtherServers()) }
				.onFailure { Timber.w(it, "Could not refresh the libraries of other servers") }
		}

		val cached = buildMap {
			put(currentServerId, currentViews.toList())
			for (server in others) viewCache[server.id to server.userId]?.let { put(server.id, it.views) }
		}
		if (cached.size < 2) return currentViews

		val preferred = preferredServerId()
		val onlyElsewhere = groupLibraries(cached)
			.filter { currentServerId !in it.views }
			.map { group -> group.views[preferred] ?: group.views.values.first() }

		return currentViews + onlyElsewhere
	}

	private data class PendingItem(val serverId: UUID, val itemId: UUID, val until: Long)

	@Volatile
	private var pendingItem: PendingItem? = null

	/**
	 * The item [openOnItsServer] is opening, once the app runs on its server. The home screen opens it on top of itself,
	 * so Back returns to the home screen instead of leaving the app. Null (and forgotten) when the switch did not happen.
	 */
	fun takePendingItem(): UUID? {
		val pending = pendingItem ?: return null
		pendingItem = null
		val valid = pending.serverId == currentServerId && pending.until > System.currentTimeMillis()
		return pending.itemId.takeIf { valid }
	}

	/**
	 * Open [item] on the server it belongs to, by restarting the app on that server's session (the same way the
	 * ServerId extra of [StartupActivity] works) and then opening the item from the home screen (see
	 * [takePendingItem]). Returns false when [item] belongs to the active server.
	 */
	fun openOnItsServer(context: Context, item: BaseItemDto?): Boolean {
		// Merged library tiles carry a server id only for their artwork; they always open the merged grid here.
		if (mergedLibraryType(item?.id) != null) return false
		val server = otherServerOf(item) ?: return false

		// Switching to a server that does not answer would end the session and show the server list
		if ((downUntil[server.id] ?: 0) > System.currentTimeMillis()) {
			Timber.w("Not opening item ${item?.id}: server ${server.id} is not reachable")
			Toast.makeText(context, context.getString(R.string.multi_server_unreachable, server.name), Toast.LENGTH_LONG).show()
			return true
		}

		val itemId = item?.id ?: return false
		Timber.i("Opening item $itemId on server ${server.id}")
		pendingItem = PendingItem(server.id, itemId, System.currentTimeMillis() + PENDING_ITEM_FOR.inWholeMilliseconds)
		val intent = Intent(context, StartupActivity::class.java).apply {
			putExtra(StartupActivity.EXTRA_SERVER_ID, server.id.toString())
			putExtra(StartupActivity.EXTRA_USER_ID, server.userId.toString())
			addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
		}
		context.startActivity(intent)
		return true
	}

	/**
	 * The "My media" tiles for the active server's [currentViews]: movies, shows and music libraries that also exist on
	 * another server become one merged tile per collection type (see [mergeLibraryTiles]).
	 */
	suspend fun mergedLibraryTiles(currentViews: List<BaseItemDto>): List<BaseItemDto> {
		val others = reachableOtherServers()
		if (others.isEmpty()) return currentViews

		val otherViews = supervisorScope {
			others.map { server ->
				async {
					// Libraries loaded before are used right away (refreshed in the background), only a first load waits
					val cached = viewCache[server.id to server.userId]
					if (cached != null) {
						if (cached.until <= System.currentTimeMillis()) scope.launch { refreshViews(server) }
						return@async cached.views
					}

					refreshViews(server).orEmpty()
				}
			}.awaitAll().flatten()
		}

		return mergeLibraryTiles(currentViews, otherViews)
	}

	private suspend fun refreshViews(server: OtherServer): List<BaseItemDto>? =
		runCatching { withTimeout(OTHER_SERVER_TIMEOUT) { views(server.id, server.userId, server.api) } }
			.onFailure { error -> markDown(server, error) }
			.getOrNull()

	/**
	 * All items of [query] from the libraries of [collectionType] on the active server and every reachable other
	 * server. Libraries are small, so each server's full list is loaded (paged, at most [LIBRARY_ITEM_CAP] items per
	 * server) and merged in memory. Other servers that fail or take longer than [LIBRARY_TIMEOUT] are left out.
	 */
	suspend fun fetchLibrary(
		collectionType: CollectionType,
		query: GetItemsRequest,
	): MultiServerResult = withContext(Dispatchers.IO) {
		val currentServerId = currentServerId
			?: return@withContext MultiServerResult(emptyList(), IllegalStateException("No session"))
		val currentUserId = sessionRepository.currentSession.value?.userId
			?: return@withContext MultiServerResult(emptyList(), IllegalStateException("No session"))
		// Only what the cards, de-duplication and sorting need: the details screen loads the full item anyway
		val baseQuery = query.copy(
			fields = ItemRepository.browseFields + ItemFields.PROVIDER_IDS + ItemFields.SORT_NAME,
			enableTotalRecordCount = true,
		)

		suspend fun loadAll(serverId: UUID, userId: UUID, api: ApiClient): List<BaseItemDto> =
			views(serverId, userId, api)
				.filter { it.collectionType == collectionType }
				.flatMap { view -> loadLibrary(api, baseQuery.copy(parentId = view.id)) }
				.take(LIBRARY_ITEM_CAP)

		supervisorScope {
			val current = async { runCatching { loadAll(currentServerId, currentUserId, api) } }
			val other = reachableOtherServers().map { server ->
				async {
					// A slow library is only left out of this grid: it must not take the server out of the home rows
					runCatching { withTimeout(LIBRARY_TIMEOUT) { loadAll(server.id, server.userId, server.api) } }
						.onFailure { error -> Timber.w(error, "Could not load the library of server ${server.id}") }
						.getOrNull()
						?.let { ServerItems(server.id, it) }
				}
			}

			val currentResult = current.await()
			MultiServerResult(
				results = listOfNotNull(currentResult.getOrNull()?.let { ServerItems(currentServerId, it) }) +
					other.awaitAll().filterNotNull(),
				currentServerError = currentResult.exceptionOrNull(),
			)
		}
	}

	private suspend fun loadLibrary(api: ApiClient, query: GetItemsRequest): List<BaseItemDto> = buildList {
		while (size < LIBRARY_ITEM_CAP) {
			val page = api.itemsApi.getItems(query.copy(startIndex = size, limit = LIBRARY_PAGE_SIZE)).content
			addAll(page.items)
			if (page.items.isEmpty() || size >= page.totalRecordCount) break
		}
	}

	private suspend fun libraryParents(parentId: UUID, others: List<OtherServer>): Map<UUID, UUID> {
		val group = runCatching { libraryGroups(others) }
			.onFailure { Timber.w(it, "Could not load libraries") }
			.getOrDefault(emptyList())
			.firstOrNull { group -> group.views.values.any { it.id == parentId } }

		// Unknown library: assume it is one of the active server
		val currentServerId = currentServerId ?: return emptyMap()
		if (group == null) return mapOf(currentServerId to parentId)
		return group.views.mapValues { (_, view) -> view.id }
	}

	private suspend fun libraryGroups(others: List<OtherServer>): List<LibraryGroup> = supervisorScope {
		val currentServerId = currentServerId ?: return@supervisorScope emptyList()
		val currentUserId = sessionRepository.currentSession.value?.userId ?: return@supervisorScope emptyList()

		val current = async { currentServerId to views(currentServerId, currentUserId, api) }
		val other = others.map { server ->
			async {
				runCatching { withTimeout(OTHER_SERVER_TIMEOUT) { server.id to views(server.id, server.userId, server.api) } }
					.onFailure { error -> markDown(server, error) }
					.getOrNull()
			}
		}

		val all = listOf(current.await()) + other.awaitAll().filterNotNull()
		groupLibraries(all.toMap(LinkedHashMap()))
	}

	private suspend fun views(serverId: UUID, userId: UUID, api: ApiClient): List<BaseItemDto> {
		val key = serverId to userId
		val now = System.currentTimeMillis()
		viewCache[key]?.takeIf { it.until > now }?.let { return it.views }

		val items = withContext(Dispatchers.IO) { api.userViewsApi.getUserViews().content.items }
			.filter { it.collectionType !in unsupportedCollectionTypes }
			.map { it.copy(serverId = serverId.toString()) }
		viewCache[key] = CachedViews(items, now + VIEWS_CACHE.inWholeMilliseconds)
		return items
	}

	private fun client(serverId: UUID, address: String, accessToken: String, userId: UUID): ApiClient {
		val key = ClientKey(address, accessToken, userId)
		clients[serverId]?.takeIf { it.key == key }?.let { return it.api }

		val client = createClient(address, accessToken, userId)
		clients[serverId] = CachedClient(key, client)
		return client
	}

	companion object {
		/**
		 * How long to wait for another server. Their clients also use short HTTP timeouts (see the Koin module).
		 */
		val OTHER_SERVER_TIMEOUT: Duration = 4.seconds

		/**
		 * How long a server that failed or timed out is left out.
		 */
		val DOWN_FOR: Duration = 3.minutes

		private val VIEWS_CACHE = 10.minutes
		private val PENDING_ITEM_FOR = 1.minutes

		/**
		 * Libraries are expected to hold hundreds of items per server; more than this per server are cut off.
		 */
		const val LIBRARY_ITEM_CAP = 5000
		private const val LIBRARY_PAGE_SIZE = 100
		private val LIBRARY_TIMEOUT = 30.seconds

		private val unsupportedCollectionTypes = setOf(CollectionType.BOOKS, CollectionType.FOLDERS)
	}
}
