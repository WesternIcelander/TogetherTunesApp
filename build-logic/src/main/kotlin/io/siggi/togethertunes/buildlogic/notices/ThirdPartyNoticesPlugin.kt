package io.siggi.togethertunes.buildlogic.notices

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.api.attributes.Attribute
import org.gradle.api.artifacts.result.ResolvedArtifactResult
import org.gradle.maven.MavenModule
import org.gradle.maven.MavenPomArtifact
import org.gradle.api.tasks.TaskProvider
import javax.inject.Inject

/**
 * `thirdPartyNotices.register(…)`: a [ThirdPartyNoticesTask] for one app over the configuration it ships (e.g.
 * `runtimeClasspath`, `releaseRuntimeClasspath`), with the POMs of everything in it resolved when the task is
 * scheduled (stored by the configuration cache, so a cached build doesn't resolve them again).
 */
class ThirdPartyNoticesPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        project.extensions.create("thirdPartyNotices", ThirdPartyNoticesExtension::class.java, project)
    }
}

abstract class ThirdPartyNoticesExtension @Inject constructor(private val project: Project) {
    /**
     * Registers [taskName] for [configuration]: [artifactType] picks the artifact files the notices inside them are
     * read from (e.g. `android-classes-jar` on Android; null: the configuration's own). The task writes
     * `build/notices/<taskName>/THIRD-PARTY-NOTICES.txt` unless [ThirdPartyNoticesTask.outputDirectory] is set.
     */
    fun register(
        taskName: String,
        configuration: String,
        artifactType: String? = null,
        /** `group:artifact:version` of libraries the app ships that the configuration doesn't list (e.g. SKIE's runtime). */
        extraModules: List<String> = emptyList(),
        configure: ThirdPartyNoticesTask.() -> Unit,
    ): TaskProvider<ThirdPartyNoticesTask> {
        val project = project
        // Looked up when the task is configured: AGP creates its variant configurations late.
        val config = project.provider { project.configurations.getByName(configuration) }
        val root = config.flatMap { it.incoming.resolutionResult.rootComponent }
        val modules = root.map { r -> (modulesOf(r) + extraModules).distinct().sorted() }
        val libraries = modules.map { ids -> resolveLibraries(project, ids).map { it.encode() } }
        val view = config.map { c ->
            c.incoming.artifactView {
                lenient(true)
                if (artifactType != null) attributes { attribute(Attribute.of("artifactType", String::class.java), artifactType) }
            }.artifacts
        }
        return project.tasks.register(taskName, ThirdPartyNoticesTask::class.java) {
            group = "build"
            description = "Writes THIRD-PARTY-NOTICES.txt for $configuration."
            this.libraries.set(libraries)
            artifactFiles.from(view.map { it.artifactFiles })
            artifactPaths.set(
                view.flatMap { it.resolvedArtifacts }.map { set ->
                    set.mapNotNull { a ->
                        val id = a.id.componentIdentifier as? ModuleComponentIdentifier ?: return@mapNotNull null
                        "${id.group}:${id.module}:${id.version}" to a.file.absolutePath
                    }.toMap()
                },
            )
            header.convention(project.rootProject.layout.projectDirectory.file("notices/header.txt"))
            overrides.convention(emptyMap())
            sectionLicenses.convention(emptyList())
            outputDirectory.convention(project.layout.buildDirectory.dir("notices/$taskName"))
            configure()
        }
    }

    private fun modulesOf(root: ResolvedComponentResult): List<String> {
        val seen = LinkedHashSet<String>()
        val visited = HashSet<ResolvedComponentResult>()
        val queue = ArrayDeque(listOf(root))
        while (queue.isNotEmpty()) {
            val c = queue.removeFirst()
            if (!visited.add(c)) continue
            (c.id as? ModuleComponentIdentifier)?.let { seen += "${it.group}:${it.module}:${it.version}" }
            for (d in c.dependencies) if (d is ResolvedDependencyResult) queue += d.selected
        }
        return seen.sorted()
    }

    /** The POMs of [ids] (and the parents they inherit licences from), read into [Library]s. */
    private fun resolveLibraries(project: Project, ids: List<String>): List<Library> {
        val poms = HashMap<String, Pom?>()
        var wanted = ids.toSet()
        repeat(8) {
            val missing = wanted.filter { it !in poms }
            if (missing.isEmpty()) return@repeat
            // An artifact resolution query reads the POM itself, without picking a variant (a detached `@pom`
            // dependency can't choose among a Kotlin/Native module's variants).
            val query = project.dependencies.createArtifactResolutionQuery()
            for (gav in missing) {
                val (g, a, v) = gav.split(":")
                query.forModule(g, a, v)
            }
            val found = HashMap<String, java.io.File>()
            for (c in query.withArtifacts(MavenModule::class.java, MavenPomArtifact::class.java).execute().resolvedComponents) {
                val id = c.id as? ModuleComponentIdentifier ?: continue
                val file = c.getArtifacts(MavenPomArtifact::class.java).filterIsInstance<ResolvedArtifactResult>().firstOrNull()?.file ?: continue
                found["${id.group}:${id.module}:${id.version}"] = file
            }
            for (gav in missing) poms[gav] = found[gav]?.let { runCatching { Pom.parse(it.readText()) }.getOrNull() }
            wanted = poms.values.filterNotNull().filter { it.licenses.isEmpty() }.mapNotNull { it.parent }.toSet()
        }
        return ids.map { gav ->
            val pom = poms[gav]
            if (pom == null) {
                val (g, a, v) = gav.split(":")
                Library(g, a, v, null, null, null, emptyList())
            } else {
                // The resolved coordinates win over the POM's (a relocated or oddly written POM).
                val (g, a, v) = gav.split(":")
                Library.of(pom) { poms[it] }.copy(group = g, artifact = a, version = v)
            }
        }
    }
}
