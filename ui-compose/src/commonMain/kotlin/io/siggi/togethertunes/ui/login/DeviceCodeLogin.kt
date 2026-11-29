package io.siggi.togethertunes.ui.login

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.siggi.togethertunes.shared.qr.QrCode
import io.siggi.togethertunes.shared.viewmodel.DeviceLoginState
import io.siggi.togethertunes.shared.viewmodel.DeviceLoginViewModel
import io.siggi.togethertunes.shared.viewmodel.SignInChoices
import io.siggi.togethertunes.shared.viewmodel.SignInMethod

/**
 * The sign-in screen's two ways in ([SignInChoices]): the leading one as a filled button, the other as a
 * smaller text button under it.
 */
@Composable
fun SignInOptions(choices: SignInChoices, onChoose: (SignInMethod) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { onChoose(choices.primary) }, modifier = Modifier.testTag("signIn.primary")) { // not-ui
            Text(choices.primaryLabel)
        }
        TextButton(onClick = { onChoose(choices.secondary) }, modifier = Modifier.testTag("signIn.secondary")) { // not-ui
            Text(choices.secondaryLabel)
        }
    }
}

/**
 * "Sign in with a code" ([DeviceLoginViewModel]): the user code large, the link to open, and a QR code
 * of the link with the code filled in. [onStartAgain] calls `start()`, [onCancel] leaves the screen.
 */
@Composable
fun DeviceCodeLogin(
    state: DeviceLoginState,
    onStartAgain: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.widthIn(max = 560.dp).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(DeviceLoginViewModel.TITLE, style = MaterialTheme.typography.headlineSmall)
        when (state) {
            DeviceLoginState.Idle, DeviceLoginState.RequestingCode -> {
                CircularProgressIndicator()
                Text(DeviceLoginViewModel.REQUESTING, style = MaterialTheme.typography.bodyMedium)
            }
            is DeviceLoginState.ShowingCode -> ShowingCode(state)
            is DeviceLoginState.SignedIn -> CircularProgressIndicator()
            is DeviceLoginState.Failed -> {
                Text(
                    state.message,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("deviceLogin.error"), // not-ui
                )
                val again = state.startAgainLabel
                if (again != null) Button(onClick = onStartAgain) { Text(again) }
            }
        }
        if (state !is DeviceLoginState.SignedIn) {
            TextButton(onClick = onCancel) { Text(DeviceLoginViewModel.CANCEL) }
        }
    }
}

@Composable
private fun ShowingCode(state: DeviceLoginState.ShowingCode) {
    Text(
        "${DeviceLoginViewModel.OPEN_LINK} ${state.linkText} ${DeviceLoginViewModel.ENTER_CODE}",
        style = MaterialTheme.typography.bodyLarge,
        textAlign = TextAlign.Center,
    )
    Text(
        state.userCode,
        fontSize = 48.sp,
        fontWeight = FontWeight.Bold,
        fontFamily = FontFamily.Monospace,
        letterSpacing = 4.sp,
        modifier = Modifier.testTag("deviceLogin.userCode"), // not-ui
    )
    Text(
        DeviceLoginViewModel.HINT,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
    val qr = state.qr
    if (qr != null) {
        Spacer(Modifier.height(4.dp))
        QrCodeImage(qr, Modifier.size(200.dp).testTag("deviceLogin.qr")) // not-ui
        Text(DeviceLoginViewModel.SCAN, style = MaterialTheme.typography.bodySmall)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
        Text(
            if (state.connectionProblem) DeviceLoginViewModel.CONNECTION_PROBLEM else DeviceLoginViewModel.WAITING,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/**
 * [qr] drawn as squares on white, with the standard quiet zone of 4 modules (QR codes are always dark on
 * light, also in dark mode, so every scanner reads them).
 */
@Composable
fun QrCodeImage(qr: QrCode, modifier: Modifier = Modifier) {
    val total = qr.size + 2 * QrCode.QUIET_ZONE
    Canvas(
        modifier = modifier
            .aspectRatio(1f)
            .semantics { contentDescription = DeviceLoginViewModel.QR_DESCRIPTION },
    ) {
        drawRect(Color.White)
        val module = size.minDimension / total
        // Whole-pixel modules where the space allows, so the code stays crisp.
        val px = if (module >= 1f) kotlin.math.floor(module) else module
        val offset = kotlin.math.floor((size.minDimension - px * qr.size) / 2)
        for (y in 0 until qr.size) {
            var x = 0
            while (x < qr.size) {
                if (!qr.isDark(x, y)) {
                    x++
                    continue
                }
                var end = x
                while (end < qr.size && qr.isDark(end, y)) end++
                drawRect(Color.Black, Offset(offset + x * px, offset + y * px), Size((end - x) * px, px))
                x = end
            }
        }
    }
}
