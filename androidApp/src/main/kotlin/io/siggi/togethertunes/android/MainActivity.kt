package io.siggi.togethertunes.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import io.siggi.togethertunes.ui.PlaceholderScreen
import io.siggi.togethertunes.ui.TogetherTunesTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            TogetherTunesTheme {
                PlaceholderScreen()
            }
        }
    }
}
