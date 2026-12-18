import eclipsep2.equinoxLauncherJar
import eclipsep2.registerPublishAppP2Repo
import eclipsep2.registerMaterializeRuntime
import eclipsep2.registerPinnedRuntimeMaterialize
import eclipsep2.registerRegeneratePinnedRuntimeBundles
import eclipsep2.pinnedRuntimeBundleCacheDir
import eclipsep2.pinnedRuntimeBundleJar
import eclipsep2.skipEclipseRuntimes
import java.security.MessageDigest

// The shared Equinox runtime of the optional commands: `pde api-baseline check`, `pde format`,
// `pde jdt-workspace init|build` (and `pde lsp init|run`, which run `jdt-workspace init`).
// It is a release asset of its own (pde-runtime-<version>.zip), not part of :pde-cli:distZip;
// users install it with `pde runtimes install`. One app bundle carries all three Eclipse
// applications (plugin.xml); the formatter loads JDT's jars from the same plugins/ directory.
// The applications' code (src/main) lives here rather than in :pde-resolver, so the CLI's own
// classpath carries none of the Eclipse platform libraries they compile against.

plugins {
  alias(libs.plugins.kotlin)
}

repositories {
  mavenCentral()
}

val appLibs by configurations.creating

// DirectApiAnalyzerHarness compiles against org.eclipse.pde.api.tools' internal (non-exported)
// packages, so an independently-versioned Maven coordinate here can silently drift from whatever
// version the runtime actually loads (see EX-106 follow-up: the NoSuchMethodError this caused).
// Source the compile-time jar from the same pinned bundle set this runtime is materialized from
// (see pinnedRuntimeBundleJar() in buildSrc), so a runtime-bundles.lock bump can't leave this on a
// different version.
val eclipseSdkDir = providers.gradleProperty("eclipseSdk").map { file(it) }
val apiToolsJar = pinnedRuntimeBundleJar(
  lockFile = provider { layout.projectDirectory.file("runtime-bundles.lock") },
  cacheDir = pinnedRuntimeBundleCacheDir(),
  sdkDir = eclipseSdkDir,
  namePrefix = "org.eclipse.pde.api.tools_"
)

dependencies {
  // Root disables default stdlib; add explicitly
  implementation(kotlin("stdlib"))
  implementation(project(":pde-resolver"))
  implementation("com.fasterxml.jackson.module:jackson-module-kotlin:2.17.1")
  // Compile (and unit-test) classpath only: in the runtime these bundles come from the OSGi
  // Require-Bundle wiring of the app bundle below, never from a flat classpath jar.
  implementation("org.eclipse.jdt:org.eclipse.jdt.core:3.45.0")
  // Pulled in transitively by org.eclipse.pde.api.tools before; declared explicitly now that
  // api.tools itself comes from the pinned jar below instead of Maven. Their own versions aren't
  // the drift-prone part (DirectApiAnalyzerHarness only reaches into api.tools' internals).
  implementation("org.eclipse.pde:org.eclipse.pde.core:3.20.0")
  implementation("org.eclipse.jdt:org.eclipse.jdt.launching:3.23.100")
  compileOnly(files(apiToolsJar))

  testImplementation(libs.junit)
  testImplementation(kotlin("test"))

  appLibs(project(":pde-resolver")) {
    isTransitive = false
  }
  appLibs("org.jetbrains.kotlin:kotlin-stdlib")
  appLibs("com.fasterxml.jackson.core:jackson-annotations:2.17.1")
  appLibs("com.fasterxml.jackson.core:jackson-core:2.17.1")
  appLibs("com.fasterxml.jackson.core:jackson-databind:2.17.1")
  appLibs("com.fasterxml.jackson.datatype:jackson-datatype-jdk8:2.17.1")
  appLibs("com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.1")
  // Pulls in kotlin-reflect, which KotlinModule needs to read the JSON input/output contracts.
  appLibs("com.fasterxml.jackson.module:jackson-module-kotlin:2.17.1")
}

val appBsn = "cn.varsa.pde"
val appVersion = "1.0.0"
val runtimeVersion = project.version.toString()

val launcherJar = equinoxLauncherJar(eclipseSdkDir)

// FeaturesAndBundlesPublisher wants a directory containing a `plugins/` folder,
// so the app bundle jar is written directly into appBundle/plugins/.
val appBundleDir = layout.buildDirectory.dir("appBundle")

val appBundleJar by tasks.registering(Jar::class) {
  description = "Package pde's Eclipse applications (API analyzer, workspace setup, JDT build) as one OSGi bundle"
  group = "build"
  archiveFileName = "$appBsn-$appVersion.jar"
  destinationDirectory = appBundleDir.map { it.dir("plugins") }

  manifest {
    attributes(
      "Bundle-ManifestVersion" to "2",
      "Bundle-SymbolicName" to "$appBsn;singleton:=true",
      "Bundle-Version" to appVersion,
      "Bundle-Name" to "pde runtime applications",
      "Bundle-RequiredExecutionEnvironment" to "JavaSE-21",
      "Bundle-ClassPath" to (
        listOf(".") + appLibs.files.sortedBy { it.name }.map { "lib/${it.name}" }
        ).joinToString(","),
      // The union of what the three applications need; the API analyzer's list covers the other two.
      "Require-Bundle" to listOf(
        "org.eclipse.equinox.app", "org.eclipse.core.runtime", "org.eclipse.core.resources",
        "org.eclipse.core.filesystem", "org.eclipse.core.filebuffers", "org.eclipse.core.variables",
        "org.eclipse.text", "org.eclipse.jdt.core", "org.eclipse.jdt.launching", "org.eclipse.pde.api.tools", "org.eclipse.pde.core"
      ).joinToString(",")
    )
  }

  from(layout.projectDirectory.file("plugin.xml"))
  // The applications themselves, at the bundle root ("." on the Bundle-ClassPath).
  from(sourceSets.main.map { it.output })
  into("lib") { from(appLibs) }
}

val publishAppP2Repo = registerPublishAppP2Repo(
  taskName = "publishAppP2Repo",
  launcherJar = launcherJar,
  sourceDir = appBundleDir,
  outputDir = layout.buildDirectory.dir("app-p2repo")
)
publishAppP2Repo { dependsOn(appBundleJar) }

// The formatter needs org.eclipse.jdt.core and org.eclipse.text (Document, TextEdit), both already
// in this set. It used to also install org.eclipse.jface.text, which drags in JFace and SWT; the
// formatter uses none of their classes, so they are left out.
val installIUs = provider {
  listOf(
    appBsn, "org.eclipse.equinox.launcher", "org.eclipse.equinox.simpleconfigurator",
    "org.eclipse.osgi.compatibility.state", "org.apache.felix.scr", "org.eclipse.pde.api.tools",
    "org.eclipse.pde.core", "org.eclipse.jdt.core", "org.eclipse.jdt.launching", "org.eclipse.text",
    // slf4j.api alone leaves the binding up to p2, which will just as happily resolve
    // slf4j.nop -- and that silently discards every log record the analyzer emits. Name the
    // binding we want so the resolution is deterministic across machines.
    "slf4j.simple"
  )
}

val sdkP2Repo = rootProject.layout.buildDirectory.dir("sdk-p2repo")
val runtimeDir = layout.buildDirectory.dir("runtime")

// Real p2.director resolution -- manual/CI-only (see registerRegeneratePinnedRuntimeBundles). Feeds
// regeneratePinnedRuntimeBundles below; NOT part of assemble (materializeRuntime is).
val p2ResolvedRuntimeDir = layout.buildDirectory.dir("p2-resolved-runtime")
val resolveRuntimeViaP2Director = registerMaterializeRuntime(
  taskName = "resolveRuntimeViaP2Director",
  launcherJar = launcherJar,
  repositoryDirs = provider { listOf(publishAppP2Repo.get().outputs.files.singleFile, sdkP2Repo.get().asFile) },
  extraRepositories = providers.gradleProperty("p2Repositories"),
  installIUs = installIUs,
  destinationDir = p2ResolvedRuntimeDir
)
resolveRuntimeViaP2Director {
  dependsOn(publishAppP2Repo, rootProject.tasks.named("publishSdkP2Repo"))
  doLast {
    val pluginsDir = p2ResolvedRuntimeDir.get().asFile.resolve("plugins")
    if (pluginsDir.listFiles { f -> f.name.startsWith("${appBsn}_") && f.name.endsWith(".jar") }.isNullOrEmpty()) {
      throw org.gradle.api.GradleException("Runtime materialization failed: $appBsn missing from $pluginsDir")
    }
  }
}

val pinnedBundleCache = pinnedRuntimeBundleCacheDir()
val lockFile = layout.projectDirectory.file("runtime-bundles.lock")

registerRegeneratePinnedRuntimeBundles(
  taskName = "regeneratePinnedRuntimeBundles",
  p2ResolvedRuntimeDir = p2ResolvedRuntimeDir,
  lockFile = provider { lockFile },
  cacheDir = pinnedBundleCache,
  // p2.director renames installed bundles to the BSN_version convention regardless of the
  // source jar's own filename (appBundleJar names it "$appBsn-$appVersion.jar", dash-separated),
  // so the exclude match must use the underscore form p2 actually produces on disk. The Equinox
  // launcher is pinned too, so the runtime's whole bundle set is reproducible from a p2 repository.
  excludeNamePrefixes = provider { listOf("${appBsn}_") }
).configure { dependsOn(resolveRuntimeViaP2Director) }

val materializeRuntime = registerPinnedRuntimeMaterialize(
  taskName = "materializeRuntime",
  lockFile = provider { lockFile },
  cacheDir = pinnedBundleCache,
  appBundlePluginsDir = appBundleDir.map { it.dir("plugins") },
  // The lock file pins the launcher (see above).
  launcherJar = null,
  destinationDir = runtimeDir
)
materializeRuntime { dependsOn(appBundleJar) }

// `pde runtimes install` reads the version from here and refuses an archive of another version:
// the app bundle embeds pde-resolver, so CLI and runtime must come from the same build.
val runtimePropertiesDir = layout.buildDirectory.dir("runtime-properties")
val writeRuntimeProperties by tasks.registering {
  description = "Write pde-runtime.properties (the CLI version the runtime belongs to)"
  group = "build"
  val version = runtimeVersion
  val bsn = appBsn
  val outputDir = runtimePropertiesDir
  inputs.property("version", version)
  outputs.dir(outputDir)
  doLast {
    val file = outputDir.get().file("pde-runtime.properties").asFile
    file.parentFile.mkdirs()
    file.writeText(
      "# The pde CLI version this runtime belongs to; installed with 'pde runtimes install'.\n" +
        "version=$version\n" +
        "applications=$bsn.api_analyzer,$bsn.workspace_setup,$bsn.jdt_build\n"
    )
  }
}

val runtimeZip by tasks.registering(Zip::class) {
  description = "Assemble the shared pde runtime archive (release asset pde-runtime-<version>.zip)"
  group = "distribution"
  dependsOn(materializeRuntime)
  from(runtimeDir)
  from(writeRuntimeProperties)
  archiveFileName = "pde-runtime-$runtimeVersion.zip"
  destinationDirectory = layout.buildDirectory.dir("distributions")
  isPreserveFileTimestamps = false
  isReproducibleFileOrder = true
}

val runtimeZipSha256 by tasks.registering {
  description = "Write the sha256 of the runtime archive next to it (sha256sum format)"
  group = "distribution"
  dependsOn(runtimeZip)
  val zipFile = layout.buildDirectory.file("distributions/pde-runtime-$runtimeVersion.zip")
  val shaFile = layout.buildDirectory.file("distributions/pde-runtime-$runtimeVersion.zip.sha256")
  inputs.file(zipFile)
  outputs.file(shaFile)
  doLast {
    val archive = zipFile.get().asFile
    val digest = MessageDigest.getInstance("SHA-256")
    archive.inputStream().use { input ->
      val buffer = ByteArray(1 shl 16)
      while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        digest.update(buffer, 0, read)
      }
    }
    val hex = digest.digest().joinToString("") { "%02x".format(it) }
    shaFile.get().asFile.writeText("$hex  ${archive.name}\n")
  }
}

tasks.register("runtimeDist") {
  description = "Build the runtime archive and its sha256 (for 'pde runtimes install --from' and the release)"
  group = "distribution"
  dependsOn(runtimeZip, runtimeZipSha256)
}

// -PskipEclipseRuntimes=true keeps `assemble`/`build` off the Eclipse-SDK path so a
// checkout without a local SDK can still compile and test; see skipEclipseRuntimes().
if (!skipEclipseRuntimes()) {
  tasks.named("assemble") {
    dependsOn("runtimeDist")
  }
}
