package io.siggi.togethertunes.ui.login

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import io.siggi.togethertunes.shared.qr.QrCode
import io.siggi.togethertunes.shared.viewmodel.DeviceLoginState
import io.siggi.togethertunes.shared.viewmodel.DeviceLoginViewModel
import io.siggi.togethertunes.shared.viewmodel.SignInChoices
import io.siggi.togethertunes.shared.viewmodel.SignInMethod
import io.siggi.togethertunes.ui.TogetherTunesTheme
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class DeviceCodeLoginTest {
    private val link = "https://tunes.example/link?code=BCDF-GHJK"
    private val showing = DeviceLoginState.ShowingCode(
        userCode = "BCDF-GHJK",
        link = "https://tunes.example/link",
        linkText = "tunes.example/link",
        qrLink = link,
        qr = QrCode.encode(link),
        connectionProblem = false,
    )

    @Test
    fun showsCodeLinkAndQr() = runComposeUiTest {
        setContent { TogetherTunesTheme { Surface { DeviceCodeLogin(showing, {}, {}) } } }
        onNodeWithTag("deviceLogin.userCode").assertIsDisplayed().assertTextEquals("BCDF-GHJK")
        onNodeWithText("tunes.example/link", substring = true).assertIsDisplayed()
        onNodeWithText(DeviceLoginViewModel.WAITING).assertIsDisplayed()

        // The QR code: the quiet zone is white, the finder pattern's corner black, module for module like QrCode.
        val qr = showing.qr!!
        val image = onNodeWithTag("deviceLogin.qr").captureToImage()
        val pixels = image.toPixelMap()
        val total = qr.size + 2 * QrCode.QUIET_ZONE
        val module = image.width / total
        val offset = (image.width - module * qr.size) / 2
        assertEquals(Color.White, pixels[1, 1])
        for (y in 0 until qr.size) for (x in 0 until qr.size) {
            val c = pixels[offset + x * module + module / 2, offset + y * module + module / 2]
            assertEquals(if (qr.isDark(x, y)) Color.Black else Color.White, c, "module $x,$y")
        }
        screenshot("device-code-login.png")
    }

    @Test
    fun connectionProblem() = runComposeUiTest {
        setContent { TogetherTunesTheme { DeviceCodeLogin(showing.copy(connectionProblem = true), {}, {}) } }
        onNodeWithText(DeviceLoginViewModel.CONNECTION_PROBLEM).assertIsDisplayed()
    }

    @Test
    fun expiredOffersANewCode() = runComposeUiTest {
        var again = 0
        var cancelled = 0
        setContent {
            TogetherTunesTheme {
                DeviceCodeLogin(
                    DeviceLoginState.Failed("expired_token", DeviceLoginViewModel.EXPIRED, DeviceLoginViewModel.GET_NEW_CODE),
                    onStartAgain = { again++ },
                    onCancel = { cancelled++ },
                )
            }
        }
        onNodeWithTag("deviceLogin.error").assertTextEquals(DeviceLoginViewModel.EXPIRED)
        onNodeWithText(DeviceLoginViewModel.GET_NEW_CODE).performClick()
        onNodeWithText(DeviceLoginViewModel.CANCEL).performClick()
        assertEquals(1, again)
        assertEquals(1, cancelled)
    }

    @Test
    fun deniedHasNoStartAgain() = runComposeUiTest {
        setContent { TogetherTunesTheme { DeviceCodeLogin(DeviceLoginState.Failed("access_denied", DeviceLoginViewModel.DENIED, null), {}, {}) } }
        onNodeWithTag("deviceLogin.error").assertTextEquals(DeviceLoginViewModel.DENIED)
        onNodeWithText(DeviceLoginViewModel.GET_NEW_CODE).assertDoesNotExist()
        onNodeWithText(DeviceLoginViewModel.TRY_AGAIN).assertDoesNotExist()
    }

    @Test
    fun signInOptionsLeadWithTheCodeOnHeadsets() = runComposeUiTest {
        val chosen = mutableListOf<SignInMethod>()
        setContent { TogetherTunesTheme { Box { SignInOptions(SignInChoices(leadWithCode = true), { chosen += it }) } } }
        onNodeWithTag("signIn.primary").assertTextEquals("Sign in with a code").performClick()
        onNodeWithTag("signIn.secondary").assertTextEquals("Sign in with the browser on this device").performClick()
        assertEquals(listOf(SignInMethod.CODE, SignInMethod.BROWSER), chosen)
    }

    @Test
    fun signInOptionsLeadWithTheBrowserElsewhere() = runComposeUiTest {
        setContent { TogetherTunesTheme { Box { SignInOptions(SignInChoices(leadWithCode = false), {}) } } }
        onNodeWithTag("signIn.primary").assertTextEquals("Sign in")
        onNodeWithTag("signIn.secondary").assertTextEquals("Sign in with a code")
    }

    /** Saves the screen for review when `-Dscreenshots.dir=…` is set (never into the repository). */
    @Suppress("unused")
    private fun androidx.compose.ui.test.ComposeUiTest.screenshot(name: String) {
        val dir = System.getProperty("screenshots.dir") ?: System.getenv("SCREENSHOTS_DIR") ?: return
        val image = onRoot().captureToImage().toAwtImage()
        ImageIO.write(image, "png", File(dir, name))
    }
}
