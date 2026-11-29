package io.siggi.togethertunes.buildlogic.uistrings

import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** Runs `checkUiStrings` in a throwaway build: a planted service name makes it (and `check`) fail. */
class CheckUiStringsTaskTest {
    @TempDir
    lateinit var dir: File

    private fun project() {
        File(dir, "settings.gradle.kts").writeText("rootProject.name = \"planted\"\n")
        File(dir, "build.gradle.kts").writeText("plugins { id(\"togethertunes.ui-strings\") }\n")
        write(
            "ui-compose/src/commonMain/kotlin/a/Fine.kt",
            "// YouTube in a comment is fine\nval label = \"Search online\"\nval route = \"/api/imports/youtube\" // not-ui\n",
        )
        write("shared/src/commonMain/kotlin/a/api/Imports.kt", "val path = \"/api/imports/youtube\"\n")
    }

    private fun write(path: String, text: String) {
        val f = File(dir, path)
        f.parentFile.mkdirs()
        f.writeText(text)
    }

    private fun runner(vararg args: String) =
        GradleRunner.create().withProjectDir(dir).withPluginClasspath().withArguments(*args, "--configuration-cache", "--stacktrace")

    @Test
    fun passesWithoutServiceNames() {
        project()
        val result = runner("checkUiStrings").build()
        assertEquals(TaskOutcome.SUCCESS, result.task(":checkUiStrings")?.outcome)
        assertTrue(File(dir, "build/reports/checkUiStrings.txt").readText().contains("1 file(s) scanned, no service names"))
    }

    @Test
    fun failsOnAPlantedName() {
        project()
        write("ui-compose/src/commonMain/kotlin/a/Planted.kt", "package a\n\nval label = \"Search YouTube\"\n")
        val result = runner("checkUiStrings").buildAndFail()
        assertEquals(TaskOutcome.FAILED, result.task(":checkUiStrings")?.outcome)
        assertTrue(result.output.contains("ui-compose/src/commonMain/kotlin/a/Planted.kt:3: \"YouTube\""), result.output)
    }

    @Test
    fun checkRunsItAndFailsOnAPlantedResourceString() {
        project()
        write("androidApp/src/main/res/values/strings.xml", "<resources>\n  <string name=\"a\">Open in Spotify</string>\n</resources>\n")
        val result = runner("check").buildAndFail()
        assertEquals(TaskOutcome.FAILED, result.task(":checkUiStrings")?.outcome)
        assertTrue(result.output.contains("androidApp/src/main/res/values/strings.xml:2: \"Spotify\""), result.output)
    }
}
