package io.siggi.togethertunes.shared.viewmodel

import io.ktor.client.engine.okhttp.OkHttp
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.colour.ThemePref
import io.siggi.togethertunes.shared.settings.SessionSettingsApi
import io.siggi.togethertunes.shared.testserver.TestServer
import kotlinx.coroutines.runBlocking
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The settings' server calls against the live test server: the preferences (a change saved and put back), the sessions
 * with this token's marked, an invite created and revoked, the profile picture set and removed, the linked logins.
 */
class SettingsLiveTest {
    private val base = TestServer.baseUrl

    @Test
    fun preferencesSessionsAndLogins() = runBlocking {
        val token = TestServer.token("B")
        ApiClient(base, { token }, OkHttp.create()).use { client ->
            val api = SessionSettingsApi(client)
            val before = UserPrefs.parse(api.settings())
            val next = before.copy(appearance = before.appearance.copy(theme = if (before.theme == ThemePref.DARK) ThemePref.LIGHT else ThemePref.DARK))
            val patch = assertNotNull(SettingsRules.prefsPatch(before, next))
            assertEquals(setOf("theme"), patch.keys)
            try {
                assertEquals(next, UserPrefs.parse(api.patchSettings(patch)))
            } finally {
                api.patchSettings(SettingsRules.prefsPatch(next, before)!!)
            }
            assertEquals(before, UserPrefs.parse(api.settings()))

            val sessions = api.sessions(null)
            assertTrue(sessions.items.any { it.current }, "this token's session is marked")
            assertTrue(sessions.items.none { it.id.isEmpty() })

            val ids = api.identities()
            api.providers()
            assertTrue(ids.items.all { it.provider.slug.isNotEmpty() })
        }
    }

    @Test
    fun theProfilePictureIsSetAndRemoved() = runBlocking {
        val token = TestServer.token("B")
        ApiClient(base, { token }, OkHttp.create()).use { client ->
            val api = SessionSettingsApi(client)
            if (api.me().avatarUrl != null) return@runBlocking // Not ours to replace.
            val img = BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB)
            val g = img.createGraphics()
            g.color = java.awt.Color(0x33, 0x66, 0xcc)
            g.fillRect(0, 0, 64, 64)
            g.dispose()
            val png = ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
            try {
                val url = api.putAvatar(png)
                assertTrue(url?.startsWith("/avatars/") == true, "$url")
                assertEquals(url, api.me().avatarUrl)
            } finally {
                api.deleteAvatar()
            }
            assertNull(api.me().avatarUrl)
        }
    }

    @Test
    fun anInviteIsCreatedAndRevoked() = runBlocking {
        val token = TestServer.token("A")
        ApiClient(base, { token }, OkHttp.create()).use { client ->
            val api = SessionSettingsApi(client)
            val created = api.createInvite(SettingsRules.inviteBody(1, "live test").getOrThrow())
            assertTrue(created.url.contains("invite="), created.url)
            assertEquals("pending", created.invite.status)
            assertTrue(api.invites(null).items.any { it.id == created.invite.id })
            val revoked = api.revokeInvite(created.invite.id)
            assertEquals("Revoked", SettingsRules.inviteStatusText(revoked))
        }
    }
}
