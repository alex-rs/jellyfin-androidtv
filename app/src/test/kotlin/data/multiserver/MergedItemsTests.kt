package org.jellyfin.androidtv.data.multiserver

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.CollectionType
import org.jellyfin.sdk.model.api.ImageType
import org.jellyfin.sdk.model.api.ItemSortBy
import org.jellyfin.sdk.model.api.SortOrder
import org.jellyfin.sdk.model.api.UserItemDataDto
import java.time.LocalDateTime
import java.util.UUID

class MergedItemsTests : FunSpec({
	// server-a.example and server-b.example
	val serverA = UUID.fromString("00000000-0000-0000-0000-0000000000aa")
	val serverB = UUID.fromString("00000000-0000-0000-0000-0000000000bb")
	val day1 = LocalDateTime.of(2024, 1, 1, 12, 0)
	val day2 = LocalDateTime.of(2024, 1, 2, 12, 0)
	val day3 = LocalDateTime.of(2024, 1, 3, 12, 0)

	fun userData(lastPlayed: LocalDateTime? = null, position: Long = 0) = UserItemDataDto(
		playbackPositionTicks = position,
		playCount = 0,
		isFavorite = false,
		played = false,
		key = "key",
		itemId = UUID.randomUUID(),
		lastPlayedDate = lastPlayed,
	)

	fun movie(
		name: String,
		year: Int? = null,
		providerIds: Map<String, String?>? = null,
		lastPlayed: LocalDateTime? = null,
		created: LocalDateTime? = null,
	) = BaseItemDto(
		id = UUID.randomUUID(),
		type = BaseItemKind.MOVIE,
		name = name,
		productionYear = year,
		providerIds = providerIds,
		userData = userData(lastPlayed),
		dateCreated = created,
	)

	fun episode(
		series: String,
		season: Int,
		number: Int,
		providerIds: Map<String, String?>? = null,
		lastPlayed: LocalDateTime? = null,
	) = BaseItemDto(
		id = UUID.randomUUID(),
		type = BaseItemKind.EPISODE,
		name = "Episode $number",
		seriesName = series,
		parentIndexNumber = season,
		indexNumber = number,
		providerIds = providerIds,
		userData = userData(lastPlayed),
	)

	fun view(name: String, type: CollectionType?) = BaseItemDto(
		id = UUID.randomUUID(),
		type = BaseItemKind.COLLECTION_FOLDER,
		name = name,
		collectionType = type,
	)

	context("isSameItem") {
		test("matches on a shared provider id") {
			isSameItem(
				movie("Some Movie", providerIds = mapOf("Tmdb" to "100", "Imdb" to "tt1")),
				movie("Some Movie (Director's Cut)", providerIds = mapOf("Imdb" to "tt1")),
			) shouldBe true
		}

		test("provider id keys and values are compared case-insensitively") {
			isSameItem(
				movie("A", providerIds = mapOf("imdb" to "TT1")),
				movie("B", providerIds = mapOf("Imdb" to "tt1")),
			) shouldBe true
		}

		test("different provider ids of the same kind are different items, even with the same name") {
			isSameItem(
				movie("Remake", 2000, providerIds = mapOf("Tmdb" to "1")),
				movie("Remake", 2000, providerIds = mapOf("Tmdb" to "2")),
			) shouldBe false
		}

		test("falls back to normalised name and year without a shared provider") {
			isSameItem(
				movie("Amélie: Part One", 2001, providerIds = mapOf("Tmdb" to "1")),
				movie("amelie part one", 2001, providerIds = mapOf("Imdb" to "tt9")),
			) shouldBe true
			isSameItem(movie("Same Name", 2001), movie("Same Name", 2002)) shouldBe false
			isSameItem(movie("Same Name"), movie("Same Name")) shouldBe false
		}

		test("different item types never match") {
			val series = movie("Show", 2010).copy(type = BaseItemKind.SERIES)
			isSameItem(movie("Show", 2010), series) shouldBe false
		}

		test("episodes fall back to series name, season and episode") {
			isSameItem(episode("The Show", 1, 2), episode("the show", 1, 2)) shouldBe true
			isSameItem(episode("The Show", 1, 2), episode("The Show", 1, 3)) shouldBe false
			isSameItem(episode("The Show", 1, 2), episode("The Show", 2, 2)) shouldBe false
			isSameItem(episode("The Show", 1, 2), episode("Other Show", 1, 2)) shouldBe false
		}

		test("episodes with a shared provider id match on it") {
			isSameItem(
				episode("Show", 1, 2, providerIds = mapOf("Tvdb" to "55")),
				episode("Show (US)", 1, 2, providerIds = mapOf("Tvdb" to "55")),
			) shouldBe true
		}
	}

	context("normalizeTitle") {
		test("strips accents, case and punctuation") {
			normalizeTitle("  Đ-test's  Café: Ünïcode!  ") shouldBe "d test s cafe unicode"
			normalizeTitle(null) shouldBe ""
		}
	}

	context("mergeServerItems") {
		test("keeps items unique to each server and stamps their server id") {
			val a = movie("Only A", 2000, lastPlayed = day1)
			val b = movie("Only B", 2000, lastPlayed = day2)

			val merged = mergeServerItems(
				listOf(ServerItems(serverA, listOf(a)), ServerItems(serverB, listOf(b))),
				preferredServerId = serverA,
				mode = MergeMode.RESUME,
			)

			merged.map { it.name } shouldContainExactly listOf("Only B", "Only A")
			merged.map { it.serverId } shouldContainExactly listOf(serverB.toString(), serverA.toString())
		}

		test("the preferred copy wins a duplicate") {
			val ids = mapOf("Tmdb" to "7")
			val onA = movie("Movie", providerIds = ids, created = day1)
			val onB = movie("Movie", providerIds = ids, created = day2)

			val preferA = mergeServerItems(
				listOf(ServerItems(serverA, listOf(onA)), ServerItems(serverB, listOf(onB))),
				preferredServerId = serverA,
				mode = MergeMode.LATEST,
			)
			preferA shouldHaveSize 1
			preferA.single().id shouldBe onA.id
			preferA.single().serverId shouldBe serverA.toString()

			val preferB = mergeServerItems(
				listOf(ServerItems(serverA, listOf(onA)), ServerItems(serverB, listOf(onB))),
				preferredServerId = serverB,
				mode = MergeMode.LATEST,
			)
			preferB.single().id shouldBe onB.id
		}

		test("the copy played more recently wins over the preferred copy") {
			val ids = mapOf("Imdb" to "tt7")
			val onA = movie("Movie", providerIds = ids, lastPlayed = day1)
			val onB = movie("Movie", providerIds = ids, lastPlayed = day3)

			val merged = mergeServerItems(
				listOf(ServerItems(serverA, listOf(onA)), ServerItems(serverB, listOf(onB))),
				preferredServerId = serverA,
				mode = MergeMode.RESUME,
			)

			merged.single().id shouldBe onB.id
			merged.single().serverId shouldBe serverB.toString()
		}

		test("a never played copy does not beat the preferred copy") {
			val ids = mapOf("Imdb" to "tt7")
			val onA = movie("Movie", providerIds = ids, lastPlayed = day1)
			val onB = movie("Movie", providerIds = ids, lastPlayed = null)

			val merged = mergeServerItems(
				listOf(ServerItems(serverB, listOf(onB)), ServerItems(serverA, listOf(onA))),
				preferredServerId = serverA,
				mode = MergeMode.RESUME,
			)

			merged.single().id shouldBe onA.id
		}

		test("the same episode on both servers appears once") {
			val onA = episode("Show", 2, 5, lastPlayed = day2)
			val onB = episode("Show", 2, 5, lastPlayed = day1)

			val merged = mergeServerItems(
				listOf(ServerItems(serverA, listOf(onA)), ServerItems(serverB, listOf(onB))),
				preferredServerId = serverB,
				mode = MergeMode.RESUME,
			)

			merged.single().id shouldBe onA.id
		}

		test("never merges two items from the same server") {
			val first = movie("Twin", 2000)
			val second = movie("Twin", 2000)

			mergeServerItems(
				listOf(ServerItems(serverA, listOf(first, second))),
				preferredServerId = serverA,
				mode = MergeMode.LATEST,
			) shouldHaveSize 2
		}

		test("resume rows are ordered by last played date, newest first") {
			val merged = mergeServerItems(
				listOf(
					ServerItems(serverA, listOf(movie("A1", 1, lastPlayed = day3), movie("A2", 2, lastPlayed = day1))),
					ServerItems(serverB, listOf(movie("B1", 3, lastPlayed = day2), movie("B2", 4, lastPlayed = null))),
				),
				preferredServerId = serverA,
				mode = MergeMode.RESUME,
			)

			merged.map { it.name } shouldContainExactly listOf("A1", "B1", "A2", "B2")
		}

		test("latest rows are ordered by date added, newest first") {
			val merged = mergeServerItems(
				listOf(
					ServerItems(serverA, listOf(movie("A1", 1, created = day2), movie("A2", 2, created = day1))),
					ServerItems(serverB, listOf(movie("B1", 3, created = day3))),
				),
				preferredServerId = serverA,
				mode = MergeMode.LATEST,
			)

			merged.map { it.name } shouldContainExactly listOf("B1", "A1", "A2")
		}

		test("next up shows one episode per series, the one furthest along") {
			val merged = mergeServerItems(
				listOf(
					ServerItems(serverA, listOf(episode("Show", 1, 3), episode("Other", 1, 1))),
					ServerItems(serverB, listOf(episode("Show", 1, 6), episode("Third", 2, 1))),
				),
				preferredServerId = serverA,
				mode = MergeMode.NEXT_UP,
			)

			merged.map { "${it.seriesName} ${it.indexNumber}" } shouldContainExactly listOf("Show 6", "Other 1", "Third 1")
			merged.first().serverId shouldBe serverB.toString()
		}

		test("next up keeps the preferred copy when both are at the same episode") {
			val onA = episode("Show", 1, 3)
			val onB = episode("Show", 1, 3)

			mergeServerItems(
				listOf(ServerItems(serverA, listOf(onA)), ServerItems(serverB, listOf(onB))),
				preferredServerId = serverB,
				mode = MergeMode.NEXT_UP,
			).single().id shouldBe onB.id
		}

		test("applies the limit after merging") {
			val merged = mergeServerItems(
				listOf(
					ServerItems(serverA, (1..5).map { movie("A$it", it, created = day1.plusMinutes(it.toLong())) }),
					ServerItems(serverB, (1..5).map { movie("B$it", it, created = day2.plusMinutes(it.toLong())) }),
				),
				preferredServerId = serverA,
				mode = MergeMode.LATEST,
				limit = 3,
			)

			merged.map { it.name } shouldContainExactly listOf("B5", "B4", "B3")
		}

		test("an empty or missing server result is fine") {
			mergeServerItems(emptyList(), preferredServerId = null, mode = MergeMode.RESUME) shouldHaveSize 0
			mergeServerItems(
				listOf(ServerItems(serverA, emptyList()), ServerItems(serverB, listOf(movie("B", 1)))),
				preferredServerId = serverA,
				mode = MergeMode.NEXT_UP,
			).map { it.name } shouldContainExactly listOf("B")
		}
	}

	context("groupLibraries") {
		test("groups libraries by collection type and name") {
			val moviesA = view("Movies", CollectionType.MOVIES)
			val showsA = view("Shows", CollectionType.TVSHOWS)
			val moviesB = view("movies", CollectionType.MOVIES)
			val musicB = view("Music", CollectionType.MUSIC)

			val groups = groupLibraries(linkedMapOf(serverA to listOf(moviesA, showsA), serverB to listOf(moviesB, musicB)))

			groups shouldHaveSize 3
			groups[0].views shouldBe mapOf(serverA to moviesA, serverB to moviesB)
			groups[1].views shouldBe mapOf(serverA to showsA)
			groups[2].views shouldBe mapOf(serverB to musicB)
		}

		test("pairs differently named libraries when there is one of that type on each server") {
			val moviesA = view("Movies", CollectionType.MOVIES)
			val filmsB = view("Films", CollectionType.MOVIES)

			groupLibraries(linkedMapOf(serverA to listOf(moviesA), serverB to listOf(filmsB))).single().views shouldBe
				mapOf(serverA to moviesA, serverB to filmsB)
		}

		test("does not guess when a server has several unmatched libraries of a type") {
			val moviesA = view("Movies", CollectionType.MOVIES)
			val kidsA = view("Kids", CollectionType.MOVIES)
			val filmsB = view("Films", CollectionType.MOVIES)

			groupLibraries(linkedMapOf(serverA to listOf(moviesA, kidsA), serverB to listOf(filmsB))) shouldHaveSize 3
		}

		test("same-named libraries on one server stay separate") {
			val first = view("Movies", CollectionType.MOVIES)
			val second = view("Movies", CollectionType.MOVIES)

			groupLibraries(linkedMapOf(serverA to listOf(first, second))) shouldHaveSize 2
		}
	}

	context("library tiles") {
		test("a type on several servers becomes one merged tile in place of the first library") {
			val moviesA = view("Movies", CollectionType.MOVIES)
			val kidsA = view("Kids", CollectionType.MOVIES)
			val photosA = view("Photos", CollectionType.PHOTOS)
			val filmsB = view("Films", CollectionType.MOVIES)

			val tiles = mergeLibraryTiles(listOf(photosA, moviesA, kidsA), listOf(filmsB))

			tiles.map { it.name } shouldContainExactly listOf("Photos", "Movies")
			tiles[0] shouldBe photosA
			tiles[1].id shouldBe mergedLibraryId(CollectionType.MOVIES)
			tiles[1].collectionType shouldBe CollectionType.MOVIES
			tiles[1].displayPreferencesId shouldBe mergedLibraryId(CollectionType.MOVIES).toString().replace("-", "")
		}

		test("a type only on another server gets a tile at the end") {
			val moviesA = view("Movies", CollectionType.MOVIES)
			val showsB = view("Shows", CollectionType.TVSHOWS)

			val tiles = mergeLibraryTiles(listOf(moviesA), listOf(showsB))

			tiles.map { it.id } shouldContainExactly listOf(moviesA.id, mergedLibraryId(CollectionType.TVSHOWS))
			tiles[1].name shouldBe "Shows"
		}

		test("a merged tile shows the picture of the library it stands in for, from that library's server") {
			val serverOfShows = UUID.randomUUID()
			val moviesA = view("Movies", CollectionType.MOVIES).copy(imageTags = mapOf(ImageType.PRIMARY to "tag-a"))
			val filmsB = view("Films", CollectionType.MOVIES)
			val showsB = view("Shows", CollectionType.TVSHOWS)
				.copy(serverId = serverOfShows.toString(), imageTags = mapOf(ImageType.PRIMARY to "tag-b"))

			val tiles = mergeLibraryTiles(listOf(moviesA), listOf(filmsB, showsB))

			tiles[0].parentPrimaryImageItemId shouldBe moviesA.id
			tiles[0].parentPrimaryImageTag shouldBe "tag-a"
			tiles[0].imageTags shouldBe null
			tiles[1].parentPrimaryImageItemId shouldBe showsB.id
			tiles[1].parentPrimaryImageTag shouldBe "tag-b"
			tiles[1].serverId shouldBe serverOfShows.toString()
		}

		test("types that cannot be merged and types only on the active server stay as they are") {
			val moviesA = view("Movies", CollectionType.MOVIES)
			val photosB = view("Photos", CollectionType.PHOTOS)

			mergeLibraryTiles(listOf(moviesA), listOf(photosB)) shouldContainExactly listOf(moviesA)
		}

		test("merged tile ids map back to their collection type only") {
			mergedLibraryType(mergedLibraryId(CollectionType.TVSHOWS)) shouldBe CollectionType.TVSHOWS
			mergedLibraryType(UUID.randomUUID()).shouldBeNull()
			mergedLibraryType(null).shouldBeNull()
		}
	}

	context("library grid") {
		test("merges duplicates and keeps unique items of both servers") {
			val ids = mapOf("Tmdb" to "5")
			val merged = mergeServerItems(
				listOf(
					ServerItems(serverA, listOf(movie("Shared", providerIds = ids), movie("Only A", 2001))),
					ServerItems(serverB, listOf(movie("Shared", providerIds = ids), movie("Only B", 2002))),
				),
				preferredServerId = serverB,
				mode = MergeMode.LIBRARY,
			)

			merged.map { it.name } shouldContainExactly listOf("Shared", "Only B", "Only A")
			merged.first().serverId shouldBe serverB.toString()
		}

		test("sorts by name, using the sort name when there is one") {
			val items = listOf(movie("b"), movie("The A").copy(sortName = "a"), movie("C"))

			sortLibraryItems(items, setOf(ItemSortBy.SORT_NAME), setOf(SortOrder.ASCENDING)).map { it.name } shouldContainExactly
				listOf("The A", "b", "C")
			sortLibraryItems(items, null, null).map { it.name } shouldContainExactly listOf("The A", "b", "C")
			sortLibraryItems(items, setOf(ItemSortBy.SORT_NAME), setOf(SortOrder.DESCENDING)).map { it.name } shouldContainExactly
				listOf("C", "b", "The A")
		}

		test("sorts by date added, newest first, items without a date last") {
			val items = listOf(movie("Old", created = day1), movie("None"), movie("New", created = day3), movie("Mid", created = day2))

			sortLibraryItems(items, listOf(ItemSortBy.DATE_CREATED, ItemSortBy.SORT_NAME), setOf(SortOrder.DESCENDING))
				.map { it.name } shouldContainExactly listOf("New", "Mid", "Old", "None")
		}

		test("ties are sorted by name") {
			val items = listOf(movie("Zed", created = day1), movie("Alpha", created = day1))

			sortLibraryItems(items, listOf(ItemSortBy.DATE_CREATED), setOf(SortOrder.DESCENDING)).map { it.name } shouldContainExactly
				listOf("Alpha", "Zed")
		}
	}
})
