package org.jellyfin.androidtv.di

import org.jellyfin.androidtv.data.multiserver.MultiServerPreferences
import org.jellyfin.androidtv.data.multiserver.MultiServerRepository
import org.jellyfin.androidtv.util.sdk.forUser
import org.jellyfin.sdk.api.client.HttpClientOptions
import org.jellyfin.sdk.model.DeviceInfo
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.module
import kotlin.time.Duration.Companion.seconds
import org.jellyfin.sdk.Jellyfin as JellyfinSdk

val multiServerModule = module {
	single { MultiServerPreferences(androidContext()) }
	single {
		val jellyfin = get<JellyfinSdk>()
		val deviceInfo = get<DeviceInfo>(defaultDeviceInfo)
		// Short timeouts: another server that is down must not hold up the home screen
		val httpClientOptions = get<HttpClientOptions>().copy(
			connectTimeout = 3.seconds,
			requestTimeout = MultiServerRepository.OTHER_SERVER_TIMEOUT,
		)

		MultiServerRepository(
			api = get(),
			authenticationStore = get(),
			sessionRepository = get(),
			userRepository = get(),
			preferences = get(),
			createClient = { address, accessToken, userId ->
				// Same per-user device id as the session would use, so the server sees the same device
				jellyfin.createApi(
					baseUrl = address,
					accessToken = accessToken,
					deviceInfo = deviceInfo.forUser(userId),
					httpClientOptions = httpClientOptions,
				)
			},
		)
	}
}
