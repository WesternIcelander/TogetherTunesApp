package io.siggi.togethertunes.buildlogic.testserver

import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.logging.Logging
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import java.io.File
import java.util.Properties
import java.util.concurrent.TimeUnit

/**
 * One throwaway TogetherTunes server per build, run by `tools/testserver.sh`: started when the first
 * task asks for it, stopped when the build ends (the script then stops the server and removes its
 * temp dir). The script's output goes to `testserver.log` in [Params.workDir].
 */
abstract class TestServerService : BuildService<TestServerService.Params>, AutoCloseable {
    interface Params : BuildServiceParameters {
        /** `tools/testserver.sh`. */
        val script: RegularFileProperty

        /** Where the script's log and info file go. */
        val workDir: DirectoryProperty
    }

    /** A running server: its base URL, the copy of the fixture's manifest, and the server log. */
    data class Info(val baseUrl: String, val manifest: String, val log: String)

    private var process: Process? = null
    private var info: Info? = null

    /** Starts the server on first use (building the jar and the fixture when needed) and waits until it is up. */
    @Synchronized
    fun info(): Info {
        info?.let { return it }
        val workDir = parameters.workDir.get().asFile.apply { mkdirs() }
        val infoFile = File(workDir, "testserver.properties").apply { delete() }
        val logFile = File(workDir, "testserver.log")
        val script = parameters.script.get().asFile
        logger.lifecycle("Starting the test server ({}; log {})", script, logFile)
        val p = ProcessBuilder(script.absolutePath, "--info-file", infoFile.absolutePath)
            .redirectErrorStream(true)
            .redirectOutput(logFile)
            .redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
            .start()
        process = p
        // Building the jar and the fixture can take a few minutes on a fresh checkout.
        val deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(15)
        while (!infoFile.isFile) {
            if (!p.isAlive) {
                throw GradleException("The test server didn't start (exit ${p.exitValue()}):\n${logFile.tail()}")
            }
            if (System.nanoTime() > deadline) {
                close()
                throw GradleException("The test server didn't start within 15 minutes:\n${logFile.tail()}")
            }
            Thread.sleep(200)
        }
        val props = Properties().apply { infoFile.reader().use { load(it) } }
        return Info(props.getProperty("baseUrl"), props.getProperty("manifest"), props.getProperty("log"))
            .also {
                info = it
                logger.lifecycle("Test server at {}", it.baseUrl)
            }
    }

    @Synchronized
    override fun close() {
        val p = process ?: return
        process = null
        info = null
        p.destroy() // SIGTERM: the script stops the server and removes its temp dir
        if (!p.waitFor(30, TimeUnit.SECONDS)) {
            p.destroyForcibly()
            p.waitFor(10, TimeUnit.SECONDS)
        }
    }

    private fun File.tail(lines: Int = 40): String =
        if (isFile) readLines().takeLast(lines).joinToString("\n") else ""

    private companion object {
        val logger = Logging.getLogger(TestServerService::class.java)
    }
}
