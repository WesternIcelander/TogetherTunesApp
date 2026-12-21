package io.siggi.togethertunes.android

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.runtime.Composable
import io.siggi.togethertunes.ui.frame.BackGesture
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * The system's back as the narrow layout's [BackGesture]: Android 14+'s predictive back gesture reports its progress
 * while the finger moves (the screen below shows behind), letting go goes back, and a cancelled gesture returns. Older
 * versions (and the back button) go back at once, with the usual animation.
 */
object PredictiveBackGesture : BackGesture {
    @Composable
    override fun Handler(enabled: Boolean, onBack: suspend (progress: Flow<Float>) -> Unit) {
        PredictiveBackHandler(enabled) { events -> onBack(events.map { it.progress }) }
    }
}
