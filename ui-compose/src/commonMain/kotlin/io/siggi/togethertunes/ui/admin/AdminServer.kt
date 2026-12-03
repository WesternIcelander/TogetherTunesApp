package io.siggi.togethertunes.ui.admin

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.StoreBuild
import io.siggi.togethertunes.shared.upload.UploadSource
import io.siggi.togethertunes.shared.viewmodel.AdminCardsViewModel
import io.siggi.togethertunes.shared.viewmodel.AdminFontsViewModel
import io.siggi.togethertunes.shared.viewmodel.AdminSettingsViewModel
import io.siggi.togethertunes.shared.viewmodel.CardScreenRow
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel
import io.siggi.togethertunes.shared.viewmodel.ScriptFontRow
import io.siggi.togethertunes.shared.viewmodel.ServerAdminRules as R
import io.siggi.togethertunes.shared.viewmodel.SettingFieldView
import io.siggi.togethertunes.ui.ServerImage

// Administration's server half (the web's `admin.ts` Settings, Fonts and Card images tabs), drawn from the shared view
// models with Material 3 controls: the storage and online video service boxes above the server settings form, the card
// fonts, and the custom card images. Files are picked with the platform's picker ([LocalAdminFilePicker]).

/** What Administration's pickers pick. */
enum class AdminFileKind {
    /** A TrueType or OpenType font. */
    FONT,

    /** A PNG or JPEG card image. */
    CARD_IMAGE,
}

/** Picks one file of a kind for Administration's uploads (fonts, card images). */
fun interface AdminFilePicker {
    fun pick(kind: AdminFileKind, onPicked: (UploadSource) -> Unit)
}

/** The platform's picker for Administration's uploads (null: the upload buttons are off). */
val LocalAdminFilePicker = staticCompositionLocalOf<AdminFilePicker?> { null }

// ---- Settings ----

/** Settings: the storage box, the note without personal data removal, the online video service box, then the form. */
@Composable
internal fun SettingsSection(vm: AdminSettingsViewModel, wide: Boolean) {
    DisposableEffect(vm) {
        vm.show()
        onDispose { vm.hide() }
    }
    val s by vm.state.collectAsState()
    Group(Modifier.testTag("admin.settings")) {
        s.error?.let { ErrorLine(it, "admin.settings.error") }
        if (!s.loaded) Muted(FrameViewModel.LOADING)
        if (!s.loaded || s.error != null) return@Group

        SectionTitle(R.STORAGE)
        s.storageLine?.let { Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("admin.storage.line")) }
        s.storageWarning?.let { ErrorLine(it, "admin.storage.warning") }
        s.cleaningNote?.let { Muted(it, "admin.settings.cleaning") }

        // A store build has no online video service box (StoreBuild; R8 drops it there).
        if (!StoreBuild.enabled && s.serviceShown) ServiceBox(vm)

        SectionTitle(R.SETTINGS_TITLE)
        for ((i, g) in s.groups.withIndex()) {
            Text(g.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp).testTag("admin.settings.group.$i"))
            for (f in g.fields) SettingField(vm, f, wide)
        }
        Notice(s.notice, s.formError, "admin.settings")
        Button(onClick = vm::save, enabled = !s.saving, modifier = Modifier.testTag("admin.settings.save")) { Text(R.SAVE_SETTINGS) }
    }
    s.question?.let { q ->
        Confirm(q, s.questionOk, "admin.settings.question", danger = false) { vm.answer(it) }
    }
}

@Composable
private fun SettingField(vm: AdminSettingsViewModel, f: SettingFieldView, wide: Boolean) {
    val tag = "admin.setting." + f.key
    Column(Modifier.fillMaxWidth().testTag(tag)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f, fill = false).let { if (wide) it.widthIn(max = 560.dp) else it }) { SettingInput(vm, f, tag) }
            TextButton(
                onClick = { vm.reset(f.key) },
                enabled = !f.resetting,
                modifier = Modifier.semantics { contentDescription = f.resetHint }.testTag("$tag.reset"),
            ) { Text(f.resetLabel) }
        }
        Small(f.defaultLine, "$tag.default")
    }
}

@Composable
private fun SettingInput(vm: AdminSettingsViewModel, f: SettingFieldView, tag: String) {
    val d = f.draft
    when (f.type) {
        "boolean" -> CheckRow(f.key, d.checked, "$tag.input") { vm.setChecked(f.key, it) }
        "enum" -> SelectChoice(f.key, f.options.map { it to it }, d.text, "$tag.input") { vm.setText(f.key, it) }
        "uploadQuota" -> Column {
            Text(f.key, style = MaterialTheme.typography.labelMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                NumberField(d.perHour, { vm.setQuota(f.key, it, d.maxItemBytes) }, "$tag.perHour", Modifier.width(120.dp))
                Text(R.PER_HOUR)
                NumberField(d.maxItemBytes, { vm.setQuota(f.key, d.perHour, it) }, "$tag.maxItemBytes", Modifier.width(180.dp))
                Text(R.BYTES_PER_ITEM)
            }
        }
        "integer" -> OutlinedTextField(
            value = d.text, onValueChange = { vm.setText(f.key, it) }, singleLine = true, label = { Text(f.key) },
            placeholder = f.placeholder?.let { p -> { Text(p) } },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.testTag("$tag.input"),
        )
        "bytes" -> OutlinedTextField(
            value = d.text, onValueChange = { vm.setText(f.key, it) }, singleLine = true, label = { Text(f.key) },
            suffix = { Text(R.UNIT_GIB) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.testTag("$tag.input"),
        )
        "text", "stringList" -> OutlinedTextField(
            value = d.text, onValueChange = { vm.setText(f.key, it) }, minLines = 3, maxLines = 8, label = { Text(f.key) },
            placeholder = f.placeholder?.let { p -> { Text(p) } },
            modifier = Modifier.fillMaxWidth().testTag("$tag.input"),
        )
        "secret" -> OutlinedTextField(
            value = d.text, onValueChange = { vm.setText(f.key, it) }, singleLine = true, label = { Text(f.key) },
            placeholder = f.placeholder?.let { p -> { Text(p) } },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth().testTag("$tag.input"),
        )
        else -> OutlinedTextField(
            value = d.text, onValueChange = { vm.setText(f.key, it) }, singleLine = true, label = { Text(f.key) },
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth().testTag("$tag.input"),
        )
    }
}

@Composable
private fun NumberField(value: String, onChange: (String) -> Unit, tag: String, modifier: Modifier) {
    OutlinedTextField(value = value, onValueChange = onChange, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = modifier.testTag(tag))
}

/** The online video service box. */
@Composable
private fun ServiceBox(vm: AdminSettingsViewModel) {
    val s by vm.state.collectAsState()
    val b = s.service
    OutlinedCard(Modifier.fillMaxWidth().testTag("admin.service")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle(R.SERVICE_TITLE)
            Muted(R.SERVICE_INTRO)
            Text(b.status, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("admin.service.status"))
            for ((i, v) in b.versions.withIndex()) Small("• $v", "admin.service.version.$i")
            b.provider?.let { Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("admin.service.provider")) }
            b.lastUpdate?.let {
                if (b.lastUpdateWarning) ErrorLine(it, "admin.service.last") else Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("admin.service.last"))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(onClick = vm::updateService, enabled = b.canUpdate && !b.busy, modifier = Modifier.testTag("admin.service.update")) { Text(R.UPDATE_NOW) }
                OutlinedButton(onClick = vm::showServiceLog, enabled = b.canShowLog && !b.busy, modifier = Modifier.testTag("admin.service.log")) { Text(R.SHOW_LOG) }
                OutlinedButton(onClick = vm::testService, enabled = !b.busy, modifier = Modifier.testTag("admin.service.test")) { Text(R.TEST_CONNECTION) }
            }
            b.result?.let {
                if (b.resultOk) Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("admin.service.result")) else ErrorLine(it, "admin.service.result")
            }
            b.log?.let { LogText(it, "admin.service.logText") }
            b.error?.let { ErrorLine(it, "admin.service.error") }
        }
    }
}

/** A log in a monospace box that scrolls sideways. */
@Composable
internal fun LogText(text: String, tag: String) {
    Box(
        Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.small)
            .horizontalScroll(rememberScrollState())
            .padding(8.dp),
    ) {
        Text(text, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, modifier = Modifier.testTag(tag))
    }
}

/** A labelled choice (the web's select) as a button with a menu. */
@Composable
internal fun SelectChoice(label: String?, choices: List<Pair<String, String>>, value: String, tag: String, enabled: Boolean = true, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column {
        label?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
        Box {
            OutlinedButton(onClick = { open = true }, enabled = enabled, modifier = Modifier.testTag(tag)) {
                Text(choices.firstOrNull { it.first == value }?.second ?: value)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                for ((v, l) in choices) {
                    DropdownMenuItem(text = { Text(l) }, onClick = {
                        open = false
                        onPick(v)
                    }, modifier = Modifier.testTag("$tag.$v"))
                }
            }
        }
    }
}

// ---- Fonts ----

/** Fonts: the card font, uploads, the script fonts with their downloads, and the characters without a font. */
@Composable
internal fun FontsSection(vm: AdminFontsViewModel, wide: Boolean) {
    DisposableEffect(vm) {
        vm.show()
        onDispose { vm.hide() }
    }
    val s by vm.state.collectAsState()
    val picker = LocalAdminFilePicker.current
    Group(Modifier.testTag("admin.fonts")) {
        s.error?.let { ErrorLine(it, "admin.fonts.error") }
        if (!s.loaded) Muted(FrameViewModel.LOADING)
        if (!s.loaded || s.error != null) return@Group

        SectionTitle(R.CARD_FONT)
        Muted(R.CARD_FONT_INTRO)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            SelectChoice(null, s.choices.map { it.value to it.label }, s.selectedFont, "admin.fonts.card") { vm.selectCardFont(it) }
            Button(onClick = vm::useCardFont, enabled = !s.busy, modifier = Modifier.testTag("admin.fonts.use")) { Text(R.USE_FONT) }
        }

        Text(R.UPLOAD_FONT_TITLE, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Muted(R.UPLOAD_FONT_INTRO)
        OutlinedButton(
            onClick = { picker?.pick(AdminFileKind.FONT) { vm.uploadFont(it) } },
            enabled = picker != null && !s.uploading,
            modifier = Modifier.testTag("admin.fonts.upload"),
        ) { Text(R.UPLOAD_FONT) }
        for (u in s.uploads) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("admin.fonts.upload.${u.id}")) {
                Text(u.line, style = MaterialTheme.typography.bodyMedium)
                DangerButton(AdminRulesDelete, "admin.fonts.upload.${u.id}.delete", enabled = !u.busy) { vm.deleteUpload(u.id) }
            }
        }

        SectionTitle(R.SCRIPT_FONTS)
        CheckRow(R.AUTO_DOWNLOAD, s.autoDownload, "admin.fonts.auto") { vm.setAutoDownload(it) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            Text(R.CJK_LABEL, style = MaterialTheme.typography.bodyMedium)
            SelectChoice(null, s.cjkVariants, s.cjkVariant, "admin.fonts.cjk") { vm.setCjkVariant(it) }
        }
        OutlinedButton(onClick = vm::askDownloadAll, enabled = s.downloadAllEnabled && !s.busy, modifier = Modifier.testTag("admin.fonts.all")) { Text(s.downloadAllLabel) }
        if (wide) TableHeader(listOf(R.COL_FONT to 2f, R.COL_SCRIPTS to 2f, R.COL_SIZE to 1f, R.COL_STATUS to 2f, "" to 1.2f))
        for (f in s.fonts) FontRow(vm, f, wide)
        Notice(s.notice, s.actionError, "admin.fonts")

        SectionTitle(R.UNCOVERED_TITLE)
        if (s.uncovered.isEmpty()) {
            Text(R.ALL_COVERED, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("admin.fonts.covered"))
        } else {
            TableHeader(listOf(R.COL_CHARACTER to 1f, R.COL_CODE_POINT to 1.2f, R.COL_SCRIPT to 1.2f, R.COL_ITEMS to 0.8f, R.COL_FONT_HAS_IT to 2f))
            for ((i, u) in s.uncovered.withIndex()) {
                Row(Modifier.fillMaxWidth().testTag("admin.fonts.uncovered.$i"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Cell(u.char, 1f)
                    Cell(u.codePoint, 1.2f)
                    Cell(u.script, 1.2f)
                    Cell(u.count, 0.8f)
                    Cell(u.font, 2f)
                }
            }
        }
    }
    s.question?.let { q -> Confirm(q, s.questionOk, "admin.fonts.question", danger = false) { vm.answerDownloadAll(it) } }
}

private const val AdminRulesDelete = io.siggi.togethertunes.shared.viewmodel.AdminRules.DELETE

@Composable
private fun FontRow(vm: AdminFontsViewModel, f: ScriptFontRow, wide: Boolean) {
    val tag = "admin.font.${f.id}"
    val action: @Composable () -> Unit = {
        OutlinedButton(onClick = { vm.fontAction(f.id) }, enabled = f.actionEnabled && !f.busy, modifier = Modifier.testTag("$tag.action")) { Text(f.action) }
    }
    if (wide) {
        Row(Modifier.fillMaxWidth().testTag(tag), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Cell(f.name, 2f)
            Cell(f.scripts, 2f)
            Cell(f.size, 1f)
            Text(f.status, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(2f).testTag("$tag.status"))
            Box(Modifier.weight(1.2f)) { action() }
        }
    } else {
        OutlinedCard(Modifier.fillMaxWidth().testTag(tag)) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(f.name, fontWeight = FontWeight.SemiBold)
                Small(f.scripts + " · " + f.size)
                Text(f.status, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("$tag.status"))
                action()
            }
        }
    }
}

@Composable
private fun TableHeader(columns: List<Pair<String, Float>>) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((label, weight) in columns) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(weight))
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.Cell(text: String, weight: Float) {
    Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(weight))
}

// ---- Card images ----

/** Card images: the server-wide image per screen, with Upload / Replace and Delete. */
@Composable
internal fun CardsSection(vm: AdminCardsViewModel) {
    val s by vm.state.collectAsState()
    val picker = LocalAdminFilePicker.current
    Group(Modifier.testTag("admin.cards")) {
        SectionTitle(R.CARDS_TITLE)
        Muted(s.intro)
        s.error?.let { ErrorLine(it, "admin.cards.error") }
        if (!s.loaded) Muted(FrameViewModel.LOADING)
        if (!s.loaded || s.error != null) return@Group
        Small(s.spec, "admin.cards.spec")
        for (c in s.screens) CardRow(vm, c, picker)
    }
    s.question?.let { (_, text) -> Confirm(text, s.questionOk, "admin.cards.question") { vm.answerDelete(it) } }
}

@Composable
private fun CardRow(vm: AdminCardsViewModel, c: CardScreenRow, picker: AdminFilePicker?) {
    val tag = "admin.card.${c.screen}"
    OutlinedCard(Modifier.fillMaxWidth().testTag(tag)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(c.label, fontWeight = FontWeight.SemiBold)
                Small(c.status, "$tag.status")
            }
            c.imageUrl?.let { url ->
                ServerImage(
                    url, c.label,
                    Modifier.widthIn(max = 360.dp).fillMaxWidth().aspectRatio(16f / 9f)
                        .background(androidx.compose.ui.graphics.Color.Black)
                        .testTag("$tag.image"),
                )
            }
            for ((i, w) in c.warnings.withIndex()) {
                Text(w, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.tertiary, modifier = Modifier.testTag("$tag.warning.$i"))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { picker?.pick(AdminFileKind.CARD_IMAGE) { vm.upload(c.screen, it) } },
                    enabled = picker != null && !c.busy,
                    modifier = Modifier.testTag("$tag.upload"),
                ) { Text(c.uploadLabel) }
                if (c.canDelete) DangerButton(AdminRulesDelete, "$tag.delete", enabled = !c.busy) { vm.askDelete(c.screen) }
            }
            c.error?.let { ErrorLine(it, "$tag.error") }
        }
    }
}
