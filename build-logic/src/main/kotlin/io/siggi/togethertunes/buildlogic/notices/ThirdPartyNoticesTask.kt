package io.siggi.togethertunes.buildlogic.notices

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.util.zip.ZipFile

/**
 * Writes an app's THIRD-PARTY-NOTICES.txt from the libraries it ships (a resolved configuration, with each library's
 * POM) and hand-written sections for what isn't a Maven dependency (bundled native code, the Java runtime, Kotlin's
 * own runtime). Registered through the `thirdPartyNotices` extension.
 */
@CacheableTask
abstract class ThirdPartyNoticesTask : DefaultTask() {
    @get:Input
    abstract val title: Property<String>

    /** The text at the top. */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val header: RegularFileProperty

    /** Hand-written sections, in order; a file that doesn't exist (e.g. a native library not fetched here) is left out. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sectionFiles: ConfigurableFileCollection

    /** Licences the hand-written sections need, besides the libraries' own. */
    @get:Input
    abstract val sectionLicenses: ListProperty<String>

    /** The libraries, [Library.encode]d. */
    @get:Input
    abstract val libraries: ListProperty<String>

    /** `group:artifact:version` → the artifact file's path, for the notices inside the jars. */
    @get:Internal
    abstract val artifactPaths: MapProperty<String, String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val artifactFiles: ConfigurableFileCollection

    /** See [NoticesRenderer.render]. */
    @get:Input
    abstract val overrides: MapProperty<String, String>

    /** The folder [FILE_NAME] is written to (a folder, so it can be a resource or asset root as it is). */
    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    companion object {
        const val FILE_NAME = "THIRD-PARTY-NOTICES.txt"
    }

    @TaskAction
    fun generate() {
        val sections = sectionFiles.files.filter { it.isFile }.map { it.readText() }
        val libs = libraries.get().map { Library.decode(it) }
        val notices = artifactPaths.get().flatMap { (gav, path) -> noticesIn(gav.substringBeforeLast(':'), File(path)) }
        val text = try {
            NoticesRenderer.render(
                title.get(), header.get().asFile.readText(), sections, sectionLicenses.get(), libs, notices, overrides.get(),
            )
        } catch (e: NoticesRenderer.UnknownLicenseException) {
            throw GradleException(e.message!!)
        }
        val dir = outputDirectory.get().asFile
        dir.deleteRecursively()
        val file = dir.resolve(FILE_NAME).apply { parentFile.mkdirs() }
        file.writeText(text)
        logger.lifecycle("Third-party notices: ${libs.size} libraries, ${notices.size} embedded notices → $file")
    }

    private fun noticesIn(library: String, file: File): List<EmbeddedNotice> {
        if (!file.isFile || file.extension !in setOf("jar", "aar", "klib", "zip")) return emptyList()
        return try {
            ZipFile(file).use { zip ->
                val out = mutableListOf<EmbeddedNotice>()
                for (e in zip.entries()) {
                    if (e.isDirectory || e.size > 200_000 || !NoticesRenderer.isNoticePath(e.name)) continue
                    val text = zip.getInputStream(e).use { it.readBytes().decodeToString() }
                    if (NoticesRenderer.isWorthIncluding(e.name, text)) out += EmbeddedNotice(library, e.name, text)
                }
                out
            }
        } catch (_: java.io.IOException) {
            emptyList()
        }
    }
}
