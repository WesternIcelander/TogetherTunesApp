package io.siggi.togethertunes.ui.rooms

import androidx.compose.runtime.Composable

/** Windows and Linux have no share sheet a JVM app can open: Copy only. */
@Composable
internal actual fun rememberShareText(): ((String) -> Unit)? = null
