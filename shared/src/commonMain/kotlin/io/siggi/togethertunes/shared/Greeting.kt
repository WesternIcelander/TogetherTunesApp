package io.siggi.togethertunes.shared

/** Placeholder until the real shared code arrives: shows that each app can call into `shared`. */
class Greeting {
    private val platform: Platform = getPlatform()

    fun greet(): String = "TogetherTunes on ${platform.name}"
}
