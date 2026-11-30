package io.siggi.togethertunes.ui.rooms

import androidx.compose.runtime.Composable

/**
 * The system's share sheet for a text (a link), or null where the platform has none (desktop: Copy only). Shared
 * links can be capabilities (a private room's stream URL): they go only where the user sends them.
 */
@Composable
internal expect fun rememberShareText(): ((String) -> Unit)?
