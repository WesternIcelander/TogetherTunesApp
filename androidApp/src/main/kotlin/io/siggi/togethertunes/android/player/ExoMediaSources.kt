package io.siggi.togethertunes.android.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.MediaSource as ExoMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.player.PlayerError
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Turns the shared [MediaSource]s into ExoPlayer media sources. Every file the app plays is a plain file
 * (`audio.m4a`, `mezz.mp4`, an original, a local copy), so they are all progressive.
 *
 * - **HTTP** goes through OkHttp ([OkHttpDataSource]) with the source's [MediaSource.Url.headers] on every
 *   request: the `Authorization: Bearer` header for the app's own `/media/` URLs ([io.siggi.togethertunes.shared.listen.bearerMedia]),
 *   none for signed URLs. A source with headers never follows a redirect (the bearer token would go along to
 *   wherever it points, as in the shared `ApiClient`).
 * - **Local files** through [FileDataSource].
 * - **Server files read through the app's range cache** ([MediaSource.Cached], PLAN.md A10 "Play while downloading")
 *   through [MediaReaderDataSource].
 * - A refused request (4xx) fails at once instead of being retried: a `403` on a signed URL means "fetch new
 *   URLs", which the sync engine's resolver does on the player's error.
 */
@OptIn(UnstableApi::class)
class ExoMediaSources(client: OkHttpClient = defaultClient()) {
    private val following = client
    private val notFollowing = client.newBuilder().followRedirects(false).followSslRedirects(false).build()

    fun create(source: MediaSource): ExoMediaSource = when (source) {
        is MediaSource.Url -> {
            val http = OkHttpDataSource.Factory(if (source.headers.isEmpty()) following else notFollowing)
                .setUserAgent(USER_AGENT)
                .setDefaultRequestProperties(source.headers)
            ProgressiveMediaSource.Factory(http)
                .setLoadErrorHandlingPolicy(NoRetryOnRefusal)
                .createMediaSource(MediaItem.fromUri(source.url))
        }
        is MediaSource.File ->
            ProgressiveMediaSource.Factory(FileDataSource.Factory())
                .setLoadErrorHandlingPolicy(NoRetryOnRefusal)
                .createMediaSource(MediaItem.fromUri(Uri.fromFile(File(source.path))))
        is MediaSource.Cached ->
            ProgressiveMediaSource.Factory(MediaReaderDataSource.Factory(source))
                .setLoadErrorHandlingPolicy(NoRetryOnRefusal)
                .createMediaSource(MediaItem.fromUri(MediaReaderDataSource.uriOf(source)))
    }

    /** ExoPlayer's policy, except that a 4xx answer is never retried. */
    private object NoRetryOnRefusal : DefaultLoadErrorHandlingPolicy() {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            val e = loadErrorInfo.exception
            if (e is HttpDataSource.InvalidResponseCodeException && e.responseCode in 400..499) return C.TIME_UNSET
            return super.getRetryDelayMsFor(loadErrorInfo)
        }
    }

    companion object {
        const val USER_AGENT = "TogetherTunes-Android" // not-ui

        /** One client for every player (shared connection pool); no overall call timeout, as a file streams for long. */
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()

        /** The shared [PlayerError] for an ExoPlayer failure (never with a URL in it: a `sig` is a credential). */
        fun playerError(e: PlaybackException, isFile: Boolean): PlayerError {
            var status: Int? = null
            var cause: Throwable? = e.cause
            while (cause != null && status == null) {
                if (cause is HttpDataSource.InvalidResponseCodeException) status = cause.responseCode
                cause = cause.cause
            }
            return playerErrorFor(e.errorCode, status, isFile, e.errorCodeName)
        }
    }
}

/**
 * Classifies an ExoPlayer error code ([PlaybackException]`.ERROR_CODE_*`) with the HTTP status of a refused
 * request, if any. A pure function, tested on the JVM (`PlayerErrorsTest`).
 */
fun playerErrorFor(errorCode: Int, httpStatus: Int?, isFile: Boolean, codeName: String): PlayerError {
    if (httpStatus != null) return PlayerError(PlayerError.Kind.HTTP, httpStatus, "HTTP $httpStatus") // not-ui
    val kind = when (errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED -> PlayerError.Kind.NETWORK
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
        PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE -> PlayerError.Kind.HTTP
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
        PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
        PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE -> PlayerError.Kind.FILE
        else -> when (errorCode / 1000) {
            2 -> if (isFile) PlayerError.Kind.FILE else PlayerError.Kind.NETWORK // other I/O
            3, 4 -> PlayerError.Kind.DECODE // parsing, decoding
            else -> PlayerError.Kind.OTHER // audio track, DRM, remote, unspecified
        }
    }
    return PlayerError(kind, null, codeName)
}
