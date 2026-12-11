package it.riri.thermostat.data

import com.apollographql.apollo.ApolloClient
import com.apollographql.apollo.api.http.HttpRequest
import com.apollographql.apollo.api.http.HttpResponse
import com.apollographql.apollo.network.http.HttpInterceptor
import com.apollographql.apollo.network.http.HttpInterceptorChain
import kotlinx.coroutines.flow.first

/** Adds `Authorization: Bearer <token>` to every request (no header when the token is blank). */
class BearerAuthInterceptor(private val token: String) : HttpInterceptor {
    override suspend fun intercept(request: HttpRequest, chain: HttpInterceptorChain): HttpResponse {
        val authorized = if (token.isBlank()) {
            request
        } else {
            request.newBuilder().addHeader("Authorization", "Bearer $token").build()
        }
        return chain.proceed(authorized)
    }
}

/** Builds (and caches) the ApolloClient from the stored server URL and token. */
class ApolloProvider(private val settings: SettingsStore) {
    private var cachedKey: Pair<String, String>? = null
    private var cachedClient: ApolloClient? = null

    /** Null when no server URL is configured yet. */
    @Synchronized
    private fun clientFor(config: AppConfig): ApolloClient? {
        val endpoint = normalizeServerUrl(config.serverUrl) ?: return null
        val key = endpoint to config.apiToken
        if (key != cachedKey) {
            cachedClient?.close()
            cachedClient = create(endpoint, config.apiToken)
            cachedKey = key
        }
        return cachedClient
    }

    suspend fun client(): ApolloClient? = clientFor(settings.config.first())

    companion object {
        /** A throw-away client, used by "Prova connessione" with values not saved yet. */
        fun create(endpoint: String, token: String): ApolloClient =
            ApolloClient.Builder()
                .serverUrl(endpoint)
                .addHttpInterceptor(BearerAuthInterceptor(token.trim()))
                .build()
    }
}
