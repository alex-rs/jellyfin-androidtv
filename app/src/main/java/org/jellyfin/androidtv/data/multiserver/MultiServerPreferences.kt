package org.jellyfin.androidtv.data.multiserver

import android.content.Context
import org.jellyfin.preference.booleanPreference
import org.jellyfin.preference.store.SharedPreferenceStore
import org.jellyfin.preference.stringPreference

/**
 * Device-wide settings for showing items from all signed-in servers on the home screen.
 */
class MultiServerPreferences(context: Context) : SharedPreferenceStore(
	sharedPreferences = context.getSharedPreferences(SHARED_PREFERENCES_NAME, Context.MODE_PRIVATE)
) {
	companion object {
		const val SHARED_PREFERENCES_NAME = "multi_server"

		/**
		 * Show items from all signed-in servers on the home screen. Off restores the stock single-server home.
		 */
		var mergeEnabled = booleanPreference("merge_enabled", true)

		/**
		 * Server whose copy wins when an item exists on several servers. Empty until first used, then the server that
		 * was active at that time (so it does not change when opening an item switches the active server).
		 */
		var preferredServerId = stringPreference("preferred_server_id", "")

		/**
		 * Comma separated ids of signed-in servers whose items are not shown. Empty: all servers are included.
		 */
		var excludedServerIds = stringPreference("excluded_server_ids", "")
	}
}
