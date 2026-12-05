package io.siggi.togethertunes.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.viewmodel.ClassifyFields
import io.siggi.togethertunes.shared.viewmodel.ClassifyTexts as A

// The show fields of the media type questions (uploads, the classify question).

/** Show name, season ("none" when empty) and episode. */
@Composable
internal fun ShowFields(
    fields: ClassifyFields,
    tag: String,
    enabled: Boolean,
    onName: (String) -> Unit,
    onSeason: (String) -> Unit,
    onEpisode: (String) -> Unit,
) {
    OutlinedTextField(
        value = fields.showName,
        onValueChange = { onName(it.take(300)) },
        label = { Text(A.SHOW_NAME) },
        singleLine = true,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().testTag("$tag.showName"),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = fields.season,
            onValueChange = onSeason,
            label = { Text(A.SEASON) },
            placeholder = { Text(A.SEASON_PLACEHOLDER) },
            singleLine = true,
            enabled = enabled,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.weight(1f).testTag("$tag.season"),
        )
        OutlinedTextField(
            value = fields.episode,
            onValueChange = onEpisode,
            label = { Text(A.EPISODE) },
            singleLine = true,
            enabled = enabled,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.weight(1f).testTag("$tag.episode"),
        )
    }
}
