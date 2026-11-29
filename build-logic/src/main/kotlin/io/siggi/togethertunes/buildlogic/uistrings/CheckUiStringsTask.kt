package io.siggi.togethertunes.buildlogic.uistrings

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.IgnoreEmptyDirectories
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/** Fails when an online service's name appears in the app's own UI strings ([UiStringScanner]). */
@CacheableTask
abstract class CheckUiStringsTask : DefaultTask() {
    /** The candidate files; [UiStringScanner.classify] decides which of them are scanned. */
    @get:InputFiles
    @get:IgnoreEmptyDirectories
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    /** The repository root that the reported paths are relative to. */
    @get:Internal
    abstract val rootDirectory: DirectoryProperty

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val root = rootDirectory.get().asFile
        var scanned = 0
        val findings = sources.files.sortedBy { it.path }.flatMap { file ->
            val path = file.relativeTo(root).invariantSeparatorsPath
            if (UiStringScanner.classify(path) == null) return@flatMap emptyList()
            scanned++
            UiStringScanner.scan(path, file.readBytes())
        }
        val reportFile = report.get().asFile
        reportFile.parentFile.mkdirs()
        if (findings.isEmpty()) {
            reportFile.writeText("checkUiStrings: $scanned file(s) scanned, no service names in UI strings.\n")
            return
        }
        val message = buildString {
            appendLine("Online service names found in the app's UI strings (CLAUDE.md: no third-party product or service names in the apps).")
            appendLine("Use generic wording (\"Search online\", \"Open in browser\", \"A link to a song or video.\").")
            appendLine("A code literal that never reaches the UI can be exempted with a `// not-ui` comment on its line.")
            findings.forEach { appendLine("  $it") }
        }
        reportFile.writeText(message)
        throw GradleException(message)
    }
}
