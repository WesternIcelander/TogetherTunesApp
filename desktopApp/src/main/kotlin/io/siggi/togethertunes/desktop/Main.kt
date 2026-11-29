package io.siggi.togethertunes.desktop

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import io.siggi.togethertunes.desktop.mpv.mpvProof
import io.siggi.togethertunes.ui.PlaceholderScreen
import io.siggi.togethertunes.ui.TogetherTunesTheme

fun main(args: Array<String>) {
    if ("--mpv-proof" in args) return mpvProof(args.toList())
    placeholderApp()
}

private fun placeholderApp() = application {
    Window(
        onCloseRequest = ::exitApplication,
        title = "TogetherTunes",
        state = rememberWindowState(width = 1000.dp, height = 700.dp),
    ) {
        TogetherTunesTheme {
            PlaceholderScreen()
        }
    }
}
