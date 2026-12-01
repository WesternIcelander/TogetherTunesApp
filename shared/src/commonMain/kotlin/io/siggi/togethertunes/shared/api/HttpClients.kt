package io.siggi.togethertunes.shared.api

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpRequestRetry
import io.ktor.http.HttpMethod
import io.siggi.togethertunes.shared.createHttpClient

/**
 * How long the platform engine keeps an idle connection pooled (OkHttp on Android and desktop). The server
 * (SiggiHTTP) advertises `Keep-Alive: timeout=15` and, 10 s after that, answers a connection that is still
 * idle with `408 Request Timeout` and closes it; a request sent on that connection reads the 408 as its own
 * answer. Dropping idle connections well before 15 s means the app never sends on one the server is about
 * to time out. (NSURLSession on Apple has no setting for it; there the 408 retry below covers it.)
 */
internal const val POOL_IDLE_SECONDS: Long = 10

/** The methods retried after a `408`: HTTP's idempotent ones (RFC 9110 §9.2.2). Never POST or PATCH. */
internal val RETRIED_AFTER_408: Set<HttpMethod> =
    setOf(HttpMethod.Get, HttpMethod.Head, HttpMethod.Options, HttpMethod.Put, HttpMethod.Delete)

/**
 * Retries an idempotent request once, at once, when it gets `408 Request Timeout`: a stale keep-alive
 * connection's answer ([POOL_IDLE_SECONDS]). The server closes that connection, so the retry goes out on
 * another one. A second 408, or a 408 to any other method, is returned as the answer. Nothing else is retried.
 */
internal fun HttpClientConfig<*>.retryStaleConnection() {
    install(HttpRequestRetry) {
        noRetry()
        retryIf(maxRetries = 1) { request, response ->
            response.status.value == 408 && request.method in RETRIED_AFTER_408
        }
        delayMillis(respectRetryAfterHeader = false) { 0L }
    }
}

/**
 * The HTTP client every shared component uses: [engine] when given (tests pass Ktor's `MockEngine`),
 * otherwise the platform's ([createHttpClient], with its short idle pool), with the stale-connection
 * retry and then [block]'s settings.
 */
internal fun appHttpClient(engine: HttpClientEngine?, block: HttpClientConfig<*>.() -> Unit = {}): HttpClient =
    (if (engine != null) HttpClient(engine) else createHttpClient()).config {
        retryStaleConnection()
        block()
    }
