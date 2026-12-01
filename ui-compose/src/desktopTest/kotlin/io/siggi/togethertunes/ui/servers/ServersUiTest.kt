package io.siggi.togethertunes.ui.servers

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import io.siggi.togethertunes.shared.viewmodel.ServerAccountRow
import io.siggi.togethertunes.shared.viewmodel.ServerRow
import io.siggi.togethertunes.shared.viewmodel.ServersSignIn
import io.siggi.togethertunes.shared.viewmodel.ServersState
import io.siggi.togethertunes.shared.viewmodel.ServersViewModel
import io.siggi.togethertunes.shared.viewmodel.SignInChoices
import io.siggi.togethertunes.shared.viewmodel.SignInMethod
import io.siggi.togethertunes.ui.TogetherTunesTheme
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class ServersUiTest {
    private class Recorder : ServersActions {
        val calls = mutableListOf<String>()
        override fun addServer(input: String) { calls += "add $input" }
        override fun choose(account: ServerAccountRow) { calls += "choose ${account.username}" }
        override fun signIn(server: ServerRow) { calls += "signIn ${server.id}" }
        override fun logOut(account: ServerAccountRow) { calls += "logOut ${account.username}" }
        override fun rename(server: ServerRow, name: String) { calls += "rename ${server.id} $name" }
        override fun remove(server: ServerRow) { calls += "remove ${server.id}" }
        override fun closeSignIn() { calls += "closeSignIn" }
        override fun signInWith(method: SignInMethod) { calls += "with $method" }
        override fun cancelCode() { calls += "cancelCode" }
    }

    private fun account(server: String, user: String, name: String, inUse: Boolean = false, signedIn: Boolean = true) =
        ServerAccountRow(server, user, name, user, inUse, signedIn,
            when {
                !signedIn -> ServersViewModel.SIGNED_OUT
                inUse -> ServersViewModel.IN_USE
                else -> ServersViewModel.SIGNED_IN
            })

    private val home = ServerRow("s1", "Home", "tunes.example", "https://tunes.example", null, inUse = true,
        accounts = listOf(account("s1", "alice", "Alice", inUse = true), account("s1", "carol", "Carol", signedIn = false)))
    private val other = ServerRow("s2", "other.example", "other.example", "https://other.example", null, inUse = false,
        accounts = listOf(account("s2", "bob", "Bob")))
    private val empty = ServerRow("s3", "lan.example:8080", "lan.example:8080", "http://lan.example:8080", null, inUse = false, accounts = emptyList())

    @Test
    fun listsWhoIsSignedInAndSwitchesLogsOutRenamesAndRemoves() = runComposeUiTest {
        val r = Recorder()
        var closed = 0
        val state = ServersState(loading = false, servers = listOf(home, other, empty), notice = ServersViewModel.NOT_REVOKED)
        setContent { TogetherTunesTheme { ServersContent(state, r, onClose = { closed++ }) } }

        onNodeWithText(ServersViewModel.TITLE).assertIsDisplayed()
        onNodeWithText("alice · " + ServersViewModel.IN_USE).assertIsDisplayed()
        onNodeWithText("carol · " + ServersViewModel.SIGNED_OUT).assertIsDisplayed()
        onNodeWithText("bob · " + ServersViewModel.SIGNED_IN).assertIsDisplayed()
        onNodeWithTag("servers.notice").assertIsDisplayed()
        screenshot("servers-list.png")

        // Only Bob offers Switch; Carol signs in again; the account in use isn't a switch.
        assertEquals(1, onAllNodesWithTag("servers.switch").fetchSemanticsNodes().size)
        onNodeWithTag("servers.switch").performClick()
        onNodeWithText(ServersViewModel.SIGN_IN_AGAIN).performClick()
        onAllNodesWithTag("servers.account")[0].performClick() // Alice, in use: nothing

        // Log out asks first.
        onAllNodesWithTag("servers.logOut")[2].performClick()
        onNodeWithText("Log out Bob on other.example?").assertIsDisplayed()
        onNodeWithTag("servers.confirm").performClick()

        // A server's menu: rename, remove (asked).
        onAllNodesWithTag("servers.menu")[0].performClick()
        onNodeWithTag("servers.rename").performClick()
        onNodeWithTag("servers.name").performTextClearance()
        onNodeWithTag("servers.name").performTextInput("Living room")
        onNodeWithTag("servers.save").performClick()
        onAllNodesWithTag("servers.menu")[2].performClick()
        onNodeWithTag("servers.remove").performClick()
        onNodeWithText("Remove lan.example:8080? You can add it again later.").assertIsDisplayed()
        onNodeWithTag("servers.confirm").performClick()

        // Sign in on the empty server, add another one, close.
        onAllNodesWithTag("servers.signIn")[2].performClick()
        onNodeWithTag("servers.address").performTextInput("music.example")
        onNodeWithTag("servers.add").performClick()
        onNodeWithTag("servers.done").performClick()

        assertEquals(
            listOf("choose bob", "choose carol", "logOut bob", "rename s1 Living room", "remove s3", "signIn s3", "add music.example"),
            r.calls,
        )
        assertEquals(1, closed)
    }

    @Test
    fun theSignInShowsTheLogoTheHintAndBothWaysIn() = runComposeUiTest {
        val r = Recorder()
        var state by mutableStateOf(ServersState(loading = false, addError = "This isn't a TogetherTunes server."))
        setContent { TogetherTunesTheme { ServersContent(state, r, onClose = null) } }

        onNodeWithText(ServersViewModel.NO_SERVERS).assertIsDisplayed()
        onNodeWithTag("servers.addError").assertIsDisplayed()
        assertEquals(0, onAllNodesWithTag("servers.done").fetchSemanticsNodes().size)
        screenshot("servers-empty.png")

        state = ServersState(loading = false, servers = listOf(home), signIn = ServersSignIn(home, SignInChoices(leadWithCode = false), error = "Signing in was cancelled."))
        waitForIdle()
        onNodeWithText(ServersViewModel.ANOTHER_ACCOUNT_HINT).assertIsDisplayed()
        onNodeWithTag("servers.signInError").assertIsDisplayed()
        screenshot("servers-signin.png")
        onNodeWithTag("signIn.primary").performClick()
        onNodeWithTag("signIn.secondary").performClick()
        onNodeWithTag("servers.back").performClick()

        state = state.copy(signIn = ServersSignIn(home, SignInChoices(leadWithCode = false), again = home.accounts[1]))
        waitForIdle()
        onNodeWithText(ServersViewModel.SIGN_IN_AGAIN_AS + "Carol (carol).").assertIsDisplayed()
        assertEquals(listOf("with BROWSER", "with CODE", "closeSignIn"), r.calls)
    }

    private fun androidx.compose.ui.test.ComposeUiTest.screenshot(name: String) {
        val dir = System.getProperty("screenshots.dir") ?: System.getenv("SCREENSHOTS_DIR") ?: return
        val image = onRoot().captureToImage().toAwtImage()
        ImageIO.write(image, "png", File(dir, name))
    }
}
