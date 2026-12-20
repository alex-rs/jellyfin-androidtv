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

const val ROUTE_HOME_PREFERRED_SERVER = "/home/preferred-server"

/**
 * The "Servers" section of the home settings: show items from all servers, and the preferred server.
 */
fun LazyListScope.multiServerHomeSettings() {
	item {
		ListSection(
			headingContent = { Text(stringResource(R.string.multi_server_section)) },
		)
	}

	item {
		val preferences = koinInject<MultiServerPreferences>()
		var mergeEnabled by rememberPreference(preferences, MultiServerPreferences.mergeEnabled)

		ListButton(
			headingContent = { Text(stringResource(R.string.multi_server_merge)) },
			captionContent = { Text(stringResource(R.string.multi_server_merge_description)) },
			trailingContent = { Checkbox(checked = mergeEnabled) },
			onClick = { mergeEnabled = !mergeEnabled },
			modifier = Modifier.focusKey("multi_server_merge")
		)
	}

	item {
		val router = LocalRouter.current
		val repository = koinInject<MultiServerRepository>()
		val preferences = koinInject<MultiServerPreferences>()
		val mergeEnabled by rememberPreference(preferences, MultiServerPreferences.mergeEnabled)
		val preferredServerId by rememberPreference(preferences, MultiServerPreferences.preferredServerId)
		val servers = remember(mergeEnabled) { repository.signedInServers() }
		val preferred = preferredServerId.toUUIDOrNull() ?: repository.currentServerId
		val caption = servers.firstOrNull { it.first == preferred }?.second
			?: stringResource(R.string.multi_server_unknown_server)

		if (mergeEnabled) ListButton(
			headingContent = { Text(stringResource(R.string.multi_server_preferred)) },
			captionContent = { Text(caption) },
			onClick = { router.push(ROUTE_HOME_PREFERRED_SERVER) },
			modifier = Modifier.focusKey(ROUTE_HOME_PREFERRED_SERVER)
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
					router.back()
				},
				modifier = Modifier.focusKey("server_$id", initialFocus = preferred == id)
			)
		}
	}
}
