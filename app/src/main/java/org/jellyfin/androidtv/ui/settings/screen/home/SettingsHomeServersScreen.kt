package org.jellyfin.androidtv.ui.settings.screen.home

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.data.multiserver.MultiServerPreferences
import org.jellyfin.androidtv.data.multiserver.MultiServerRepository
import org.jellyfin.androidtv.data.multiserver.formatServerIds
import org.jellyfin.androidtv.data.multiserver.parseServerIds
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.base.form.Checkbox
import org.jellyfin.androidtv.ui.base.form.RadioButton
import org.jellyfin.androidtv.ui.base.list.ListButton
import org.jellyfin.androidtv.ui.base.list.ListSection
import org.jellyfin.androidtv.ui.navigation.LocalRouter
import org.jellyfin.androidtv.ui.navigation.focus.focusKey
import org.jellyfin.androidtv.ui.settings.compat.rememberPreference
import org.jellyfin.androidtv.ui.settings.composable.SettingsColumn
import org.jellyfin.sdk.model.serializer.toUUIDOrNull
import org.koin.compose.koinInject
import org.koin.java.KoinJavaComponent

const val ROUTE_HOME_PREFERRED_SERVER = "/home/preferred-server"

/**
 * The "Servers" section of the home settings: show items from all servers, the preferred server and which signed-in
 * servers take part. Every change refreshes the home rows right away.
 */
fun LazyListScope.multiServerHomeSettings() {
	item {
		ListSection(
			headingContent = { Text(stringResource(R.string.multi_server_section)) },
		)
	}

	mergeToggleItem()
	preferredServerItem()
	includedServerItems()
}

private fun LazyListScope.mergeToggleItem() {
	item {
		val repository = koinInject<MultiServerRepository>()
		val preferences = koinInject<MultiServerPreferences>()
		var mergeEnabled by rememberPreference(preferences, MultiServerPreferences.mergeEnabled)

		ListButton(
			headingContent = { Text(stringResource(R.string.multi_server_merge)) },
			captionContent = { Text(stringResource(R.string.multi_server_merge_description)) },
			trailingContent = { Checkbox(checked = mergeEnabled) },
			onClick = {
				// Stored right away (rememberPreference stores later), so rows reloading on the change read the new value
				mergeEnabled = !mergeEnabled
				preferences[MultiServerPreferences.mergeEnabled] = mergeEnabled
				repository.onSettingsChanged()
			},
			modifier = Modifier.focusKey("multi_server_merge")
		)
	}
}

private fun LazyListScope.preferredServerItem() {
	item {
		val router = LocalRouter.current
		val repository = koinInject<MultiServerRepository>()
		val preferences = koinInject<MultiServerPreferences>()
		val mergeEnabled by rememberPreference(preferences, MultiServerPreferences.mergeEnabled)
		val preferredServerId by rememberPreference(preferences, MultiServerPreferences.preferredServerId)
		val names = remember { repository.serverNames() }
		val preferred = preferredServerId.toUUIDOrNull() ?: repository.currentServerId
		val caption = names[preferred] ?: stringResource(R.string.multi_server_unknown_server)

		if (mergeEnabled) ListButton(
			headingContent = { Text(stringResource(R.string.multi_server_preferred)) },
			captionContent = { Text(caption) },
			onClick = { router.push(ROUTE_HOME_PREFERRED_SERVER) },
			modifier = Modifier.focusKey(ROUTE_HOME_PREFERRED_SERVER)
		)
	}
}

private fun LazyListScope.includedServerItems() {
	// Signed-in servers other than the active one, each can be left out
	val otherServers = KoinJavaComponent.get<MultiServerRepository>(MultiServerRepository::class.java).signedInOtherServers()
	if (otherServers.isEmpty()) return

	item {
		val preferences = koinInject<MultiServerPreferences>()
		val mergeEnabled by rememberPreference(preferences, MultiServerPreferences.mergeEnabled)
		if (mergeEnabled) ListSection(
			headingContent = { Text(stringResource(R.string.multi_server_included)) },
			captionContent = { Text(stringResource(R.string.multi_server_included_description)) },
		)
	}

	items(otherServers, key = { it.id }) { server ->
		val repository = koinInject<MultiServerRepository>()
		val preferences = koinInject<MultiServerPreferences>()
		val mergeEnabled by rememberPreference(preferences, MultiServerPreferences.mergeEnabled)
		var excluded by rememberPreference(preferences, MultiServerPreferences.excludedServerIds)
		val included = server.id !in parseServerIds(excluded)

		if (mergeEnabled) ListButton(
			headingContent = { Text(server.name) },
			trailingContent = { Checkbox(checked = included) },
			onClick = {
				val ids = parseServerIds(excluded)
				excluded = formatServerIds(if (included) ids + server.id else ids - server.id)
				preferences[MultiServerPreferences.excludedServerIds] = excluded
				repository.onSettingsChanged()
			},
			modifier = Modifier.focusKey("multi_server_include_${server.id}")
		)
	}
}

@Composable
fun SettingsHomePreferredServerScreen() {
	val router = LocalRouter.current
	val repository = koinInject<MultiServerRepository>()
	val preferences = koinInject<MultiServerPreferences>()
	var preferredServerId by rememberPreference(preferences, MultiServerPreferences.preferredServerId)
	val servers = remember { repository.signedInServers() }
	val preferred = preferredServerId.toUUIDOrNull() ?: repository.currentServerId

	SettingsColumn {
		item {
			ListSection(
				overlineContent = { Text(stringResource(R.string.home_prefs).uppercase()) },
				headingContent = { Text(stringResource(R.string.multi_server_preferred)) },
				captionContent = { Text(stringResource(R.string.multi_server_preferred_description)) },
			)
		}

		items(servers) { (id, name) ->
			ListButton(
				headingContent = { Text(name) },
				trailingContent = { RadioButton(checked = preferred == id) },
				onClick = {
					preferredServerId = id.toString()
					preferences[MultiServerPreferences.preferredServerId] = preferredServerId
					repository.onSettingsChanged()
					router.back()
				},
				modifier = Modifier.focusKey("server_$id", initialFocus = preferred == id)
			)
		}
	}
}
