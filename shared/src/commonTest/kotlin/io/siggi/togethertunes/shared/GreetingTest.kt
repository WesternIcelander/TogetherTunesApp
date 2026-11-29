package io.siggi.togethertunes.shared

import kotlin.test.Test
import kotlin.test.assertTrue

class GreetingTest {
    @Test
    fun greetingNamesTheAppAndPlatform() {
        val text = Greeting().greet()
        assertTrue(text.startsWith("TogetherTunes on "), text)
        assertTrue(text.length > "TogetherTunes on ".length, text)
    }

    @Test
    fun httpClientHasAnEngine() {
        createHttpClient().use { client ->
            assertTrue(client.engine.toString().isNotEmpty())
        }
    }
}
