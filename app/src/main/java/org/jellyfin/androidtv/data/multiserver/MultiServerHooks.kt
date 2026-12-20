package org.jellyfin.androidtv.data.multiserver

import android.content.Context
import android.view.KeyEvent
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.model.api.BaseItemDto
import org.koin.core.context.GlobalContext
import java.util.UUID

/**
 * Small entry points for the places in the app that need to know about items from other servers. They do nothing
 * when the feature is off, so these places behave like the stock app.
 */
private fun multiServerRepository(): MultiServerRepository? = GlobalContext.getOrNull()?.getOrNull()

/**
 * The [ApiClient] of the server [item] belongs to: this client for items of the active server, the other server's
 * client for items shown from another server. Use it for image URLs and item lookups.
 */
fun ApiClient.forItem(item: BaseItemDto?): ApiClient {
	if (item?.serverId == null) return this
	return multiServerRepository()?.otherServerOf(item)?.api ?: this
}

/**
 * Open [item] on the server it belongs to when that is another server. Returns false for items of the active server,
 * which the caller then opens as usual.
 */
fun openOnItsServer(context: Context, item: BaseItemDto?): Boolean {
	if (item?.serverId == null) return false
	return multiServerRepository()?.openOnItsServer(context, item) == true
}

/**
 * The item of another server that is being opened, once the app runs on that server (see
 * [MultiServerRepository.takePendingItem]).
 */
fun takePendingOtherServerItem(): UUID? = multiServerRepository()?.takePendingItem()

/**
 * Handle a remote key for [item] when it belongs to another server: play and menu open it on its server (the actions
 * behind them would run on the active server, where the item does not exist). Returns null for items of the active
 * server, which the caller then handles as usual.
 */
fun handleOtherServerKey(context: Context, keyCode: Int, item: BaseItemDto?): Boolean? {
	if (item?.serverId == null) return null
	val repository = multiServerRepository() ?: return null
	if (repository.otherServerOf(item) == null) return null

	return when (keyCode) {
		KeyEvent.KEYCODE_MEDIA_PLAY,
		KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
		KeyEvent.KEYCODE_MENU,
		KeyEvent.KEYCODE_BUTTON_Y -> repository.openOnItsServer(context, item)

		else -> false
	}
}
