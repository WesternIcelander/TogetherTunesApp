package io.siggi.togethertunes.android

import android.app.Application
import io.siggi.togethertunes.shared.StoreBuild

/**
 * The app's process: sets [StoreBuild] from the build type (`store`: the Google Play build, PLAN.md A12) before any
 * activity or service runs. In the minified store build R8 knows the flag is always true (store-rules.pro).
 */
class TogetherTunesApplication : Application() {
    override fun onCreate() {
        StoreBuild.enabled = BuildConfig.STORE_BUILD
        super.onCreate()
    }
}
