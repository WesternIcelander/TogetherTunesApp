package io.siggi.togethertunes.buildlogic.testserver

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.testing.Test
import org.gradle.process.CommandLineArgumentProvider

/**
 * Adds the `testServer` extension: `testServer.useIn(task)` gives a test task a running TogetherTunes
 * server (`tools/testserver.sh`, one per build, shared by every task that uses it). The tests read
 * the system properties `togethertunes.testserver.baseUrl`, `.manifest` and `.log`.
 */
class TestServerPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val root = project.rootProject.layout
        val service = project.gradle.sharedServices.registerIfAbsent("togethertunesTestServer", TestServerService::class.java) {
            parameters.script.set(root.projectDirectory.file("tools/testserver.sh"))
            parameters.workDir.set(root.buildDirectory.dir("testserver"))
        }
        project.extensions.create("testServer", TestServerExtension::class.java, service)
    }
}

abstract class TestServerExtension(private val service: Provider<TestServerService>) {
    /** The task starts the server (when it isn't running yet) before its tests and never counts as up to date. */
    fun useIn(task: Test) {
        task.usesService(service)
        task.jvmArgumentProviders.add(ServerProperties(service))
        task.outputs.upToDateWhen { false }
    }
}

/** Starts the server when the test JVM's arguments are computed, i.e. only when the task runs. */
private class ServerProperties(@get:Internal val service: Provider<TestServerService>) : CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> {
        val info = service.get().info()
        return listOf(
            "-Dtogethertunes.testserver.baseUrl=${info.baseUrl}",
            "-Dtogethertunes.testserver.manifest=${info.manifest}",
            "-Dtogethertunes.testserver.log=${info.log}",
        )
    }
}
