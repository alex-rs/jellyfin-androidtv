package org.jellyfin.androidtv.data.multiserver

import org.jellyfin.androidtv.auth.model.AuthenticationStoreServer
import org.jellyfin.androidtv.ui.startup.pickSignedInUser
import org.jellyfin.sdk.model.serializer.toUUIDOrNull
import java.util.UUID

/**
 * A stored server other than the active one, with the user to show its items for.
 */
data class SignedInServer(
	val id: UUID,
	val name: String,
	val address: String,
	val userId: UUID,
	val accessToken: String,
)

/**
 * The stored servers, other than [currentServerId], that have a signed-in user (a stored access token). Each server
 * gets exactly one user: the most recently used signed-in user on that server, the one the app would sign in with
 * when switching to it. User names do not have to match across servers. Sorted by server name.
 */
fun selectSignedInOtherServers(
	servers: Map<UUID, AuthenticationStoreServer>,
	currentServerId: UUID,
): List<SignedInServer> = servers
	.filterKeys { it != currentServerId }
	.mapNotNull { (serverId, server) ->
		val userId = pickSignedInUser(server.users, lastUserId = null) ?: return@mapNotNull null
		val accessToken = server.users[userId]?.accessToken ?: return@mapNotNull null
		SignedInServer(serverId, server.name, server.address, userId, accessToken)
	}
	.sortedBy { it.name.lowercase() }

/**
 * Parse the stored list of excluded server ids. Unknown entries are ignored.
 */
fun parseServerIds(value: String): Set<UUID> = value
	.split(',')
	.mapNotNull { it.trim().toUUIDOrNull() }
	.toSet()

/**
 * Format server ids for storing them, the inverse of [parseServerIds].
 */
fun formatServerIds(ids: Set<UUID>): String = ids.map { it.toString() }.sorted().joinToString(",")
