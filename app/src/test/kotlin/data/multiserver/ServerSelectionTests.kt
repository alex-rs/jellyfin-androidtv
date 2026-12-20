package org.jellyfin.androidtv.data.multiserver

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.jellyfin.androidtv.auth.model.AuthenticationStoreServer
import org.jellyfin.androidtv.auth.model.AuthenticationStoreUser
import java.util.UUID

class ServerSelectionTests : FunSpec({
	val serverA = UUID.fromString("00000000-0000-0000-0000-0000000000aa")
	val serverB = UUID.fromString("00000000-0000-0000-0000-0000000000bb")
	val serverC = UUID.fromString("00000000-0000-0000-0000-0000000000cc")
	val user1 = UUID.fromString("00000000-0000-0000-0000-000000000001")
	val user2 = UUID.fromString("00000000-0000-0000-0000-000000000002")

	fun user(name: String, lastUsed: Long, token: String? = "token-$name") =
		AuthenticationStoreUser(name = name, lastUsed = lastUsed, accessToken = token)

	fun server(name: String, users: Map<UUID, AuthenticationStoreUser>) =
		AuthenticationStoreServer(name = name, address = "https://$name", users = users)

	test("includes other servers whatever the user name, never the active server") {
		val servers = mapOf(
			serverA to server("server-a.example", mapOf(user1 to user("viewer", 1))),
			serverB to server("server-b.example", mapOf(user2 to user("someone-else", 1))),
		)

		val selected = selectSignedInOtherServers(servers, currentServerId = serverA)

		selected.map { it.id } shouldContainExactly listOf(serverB)
		selected.single().userId shouldBe user2
		selected.single().accessToken shouldBe "token-someone-else"
		selected.single().address shouldBe "https://server-b.example"
	}

	test("uses the most recently used signed-in user of a server, one user per server") {
		val servers = mapOf(
			serverB to server(
				"server-b.example",
				mapOf(user1 to user("older", 1), user2 to user("newer", 2)),
			),
		)

		selectSignedInOtherServers(servers, currentServerId = serverA).single().userId shouldBe user2
	}

	test("skips signed-out users and servers without a signed-in user") {
		val servers = mapOf(
			serverB to server(
				"server-b.example",
				mapOf(user1 to user("signed-in", 1), user2 to user("signed-out", 2, token = null)),
			),
			serverC to server("server-c.example", mapOf(user1 to user("signed-out", 1, token = null))),
		)

		val selected = selectSignedInOtherServers(servers, currentServerId = serverA)
		selected.map { it.id } shouldContainExactly listOf(serverB)
		selected.single().userId shouldBe user1
	}

	test("sorts servers by name") {
		val servers = mapOf(
			serverC to server("Server-C.example", mapOf(user1 to user("x", 1))),
			serverB to server("server-b.example", mapOf(user1 to user("x", 1))),
		)

		selectSignedInOtherServers(servers, currentServerId = serverA).map { it.id } shouldContainExactly listOf(serverB, serverC)
	}

	test("no stored servers") {
		selectSignedInOtherServers(emptyMap(), currentServerId = serverA).shouldBeEmpty()
	}

	test("server id lists round-trip and ignore junk") {
		parseServerIds("") shouldBe emptySet()
		parseServerIds(formatServerIds(setOf(serverB, serverC))) shouldBe setOf(serverB, serverC)
		parseServerIds(" $serverB , not-an-id,,") shouldBe setOf(serverB)
	}
})
