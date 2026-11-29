package io.siggi.togethertunes.buildlogic.uistrings

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.language.base.plugins.LifecycleBasePlugin

/** Registers `checkUiStrings` on the root project and makes `check` depend on it. */
class UiStringsPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        require(project == project.rootProject) { "togethertunes.ui-strings belongs on the root project" }
        project.pluginManager.apply(LifecycleBasePlugin::class.java)
        val root = project.layout.projectDirectory
        val checkUiStrings = project.tasks.register("checkUiStrings", CheckUiStringsTask::class.java) {
            group = LifecycleBasePlugin.VERIFICATION_GROUP
            description = "Fails when an online service's name appears in the app's UI strings."
            rootDirectory.set(root)
            sources.from(
                project.fileTree(root) {
                    UiStringScanner.APP_DIRS.forEach { dir ->
                        UiStringScanner.EXTENSIONS.forEach { ext -> include("$dir/**/*.$ext") }
                    }
                    exclude("**/build/**", "**/.gradle/**", "**/.kotlin/**", "**/DerivedData/**", "**/*.xcodeproj/**")
                },
            )
            report.set(project.layout.buildDirectory.file("reports/checkUiStrings.txt"))
        }
        project.tasks.named(LifecycleBasePlugin.CHECK_TASK_NAME) { dependsOn(checkUiStrings) }
    }
}
