package cn.varsa.pde.resolver.compile

import org.eclipse.jdt.internal.compiler.batch.Main
import java.io.ByteArrayOutputStream
import java.io.PrintWriter
import java.nio.file.Files
import cn.varsa.pde.resolver.workspace.WorkspaceDefaults
import java.nio.file.Path
import java.util.Properties
import java.util.jar.JarFile
import java.util.logging.Logger
import kotlin.io.path.exists
import kotlin.io.path.isDirectory

class EcjCompiler : CompilerPort {

  private val logger = Logger.getLogger(EcjCompiler::class.java.name)

  override fun compile(spec: CompileSpec): BundleCompileResult {
    val bundleRoot = Path.of(spec.bundlePath)
    val outDir = spec.outputDirectory?.let { Path.of(it) }
      ?: bundleRoot.resolve(WorkspaceDefaults.DEFAULT_OUTPUT_DIR)

    val sourceRoots = spec.sourceRoots
      .map { Path.of(it) }
      .filter { it.exists() && it.isDirectory() }
    val allSources = sourceRoots
      .flatMap { root -> Files.walk(root).filter { p -> p.toString().endsWith(".java") }.toList() }
    val (lockFiles, sources) = allSources.partition { path ->
      path.fileName?.toString()?.startsWith(".#") == true
    }
    if (lockFiles.isNotEmpty()) {
      val preview = lockFiles.take(3).joinToString(", ") { it.toString() }
      val suffix = if (lockFiles.size > 3) " ... and ${lockFiles.size - 3} more" else ""
      logger.info("Ignoring ${lockFiles.size} editor lock file(s) from compilation: $preview$suffix")
    }

    if (sources.isEmpty()) {
      return BundleCompileResult(
        spec.bsn,
        success = true,
        output = "No sources; skipped",
        durationMillis = 0,
        skipped = true
      )
    }

    // Processors are never executed (see -proc:none below), so their presence is reported
    // as a warning: the bundle only breaks if it needs the sources they would generate, and
    // then it fails on its own with an unresolved-type error naming the generated type.
    val processorReasons = detectAnnotationProcessors(bundleRoot, spec.ownClasspath)
    val processorWarning = if (processorReasons.isEmpty()) {
      null
    } else {
      buildString {
        append("WARNING: Annotation processors on this bundle's own classpath are not run (-proc:none).\n")
        processorReasons.forEach { append("- ").append(it).append('\n') }
        append("Compilation only fails if this bundle needs the sources they would generate.")
      }
    }

    val args = mutableListOf<String>()
    val prefsFile = writeDiagnosticPrefs(spec.compilerPrefs)
    prefsFile?.let { args += listOf("-properties", it.toString()) }
    args += listOf("-d", outDir.toString())

    val classpath = spec.classpath.filter { it.isNotBlank() }
    if (classpath.isNotEmpty()) {
      args += listOf("-classpath", classpath.joinToString(System.getProperty("path.separator")))
    }

    val sourceLevel = compilerSourceLevel(spec) ?: "17"
    val targetLevel = compilerTargetLevel(spec, sourceLevel)
    args += listOf("-source", sourceLevel, "-target", targetLevel)
    args += listOf("-encoding", "UTF-8")
    args += listOf("-proc:none") // processors are unsupported for now
    debugFlag(spec)?.let { args += it }

    args += sources.map { it.toString() }

    val baos = ByteArrayOutputStream()
    val writer = PrintWriter(baos, true)
    val compiler = Main(writer, writer, false, null, null)
    val success = try {
      compiler.compile(args.toTypedArray())
    } finally {
      prefsFile?.let { Files.deleteIfExists(it) }
    }
    // The class-file scan opens every class file on the classpath (tens of thousands for a
    // typical target platform), so it runs only to explain a failed compile.
    val classfileWarning = if (success) null else classfileVersionWarning(spec, classpath, targetLevel)

    return BundleCompileResult(
      spec.bsn,
      success = success,
      output = baos.toString(),
      durationMillis = 0,
      skipped = false,
      warnings = listOfNotNull(processorWarning, classfileWarning).map { it.trimEnd() },
      warningCount = compiler.globalWarningsCount + compiler.globalTasksCount,
      infoCount = compiler.globalInfoCount
    )
  }

  private fun classfileVersionWarning(spec: CompileSpec, classpath: List<String>, targetLevel: String): String? {
    val classfileMajor = ClassfileVersionChecker.classMajorForLevel(targetLevel) ?: return null
    val targetVersion = ClassfileVersionChecker.javaVersionForLevel(targetLevel)
    val mismatches = ClassfileVersionChecker.findMismatches(classpath, classfileMajor, targetVersion)
    if (mismatches.isEmpty()) return null
    return buildString {
      append("WARNING: Classpath contains class files requiring a newer Java version than the bundle target.\n")
      append("Target: Java ").append(targetLevel)
      spec.executionEnvironment?.let { append(" (BREE ").append(it).append(")") }
      append("; max classfile version ").append(classfileMajor).append(".\n")
      mismatches.take(2).forEach { mismatch ->
        append("- ")
          .append(mismatch.classpathEntry)
          .append(": ")
          .append(mismatch.classFile)
          .append(" (major ")
          .append(mismatch.majorVersion)
          .append(")\n")
      }
      if (mismatches.size > 2) {
        append("... and ").append(mismatches.size - 2).append(" more\n")
      }
      append("Use a target platform built for Java ")
        .append(targetLevel)
        .append(" or update the bundle BREE/compile prefs to match the target.")
    }
  }

  /**
   * Write the bundle's Eclipse compiler preferences (problem severities, null-analysis config,
   * task tags, javadoc validation) to a temporary file for ECJ's `-properties`, so diagnostics match
   * what the IDE shows for this bundle; null when there are none. Only diagnostic configuration is
   * forwarded: language levels and debug flags are owned by the explicit -source/-target/-g
   * arguments, and forwarding a compliance key would let the properties file contradict them.
   */
  private fun writeDiagnosticPrefs(compilerPrefs: Map<String, String>): Path? {
    val entries = compilerPrefs.filterKeys { key -> DIAGNOSTIC_PREF_PREFIXES.any { key.startsWith(it) } }
    if (entries.isEmpty()) return null
    val file = Files.createTempFile("ecj-prefs-", ".properties")
    val properties = Properties()
    entries.forEach { (key, value) -> properties.setProperty(key, value) }
    Files.newOutputStream(file).use { properties.store(it, null) }
    return file
  }

  private fun compilerSourceLevel(spec: CompileSpec): String? =
    spec.compilerPrefs["org.eclipse.jdt.core.compiler.source"]
      ?: spec.executionEnvironment?.let(CompilerLevels::levelFromExecutionEnvironment)

  private fun compilerTargetLevel(spec: CompileSpec, fallback: String): String =
    spec.compilerPrefs["org.eclipse.jdt.core.compiler.codegen.targetPlatform"]
      ?: spec.compilerPrefs["org.eclipse.jdt.core.compiler.compliance"]
      ?: spec.executionEnvironment?.let(CompilerLevels::levelFromExecutionEnvironment)
      ?: fallback

  private fun debugFlag(spec: CompileSpec): String? {
    val line = spec.compilerPrefs["org.eclipse.jdt.core.compiler.debug.lineNumber"] == "generate"
    val vars = spec.compilerPrefs["org.eclipse.jdt.core.compiler.debug.localVariable"] == "generate"
    val source = spec.compilerPrefs["org.eclipse.jdt.core.compiler.debug.sourceFile"] == "generate"
    if (!line && !vars && !source) return null
    if (line && vars && source) return "-g"
    val parts = buildList {
      if (line) add("lines")
      if (vars) add("vars")
      if (source) add("source")
    }
    return "-g:" + parts.joinToString(",")
  }

  /**
   * Detects annotation processing configured *for this bundle*: a JDT APT factorypath in the
   * bundle root, or a processor-declaring jar on the bundle's own classpath (its output dir and
   * Bundle-ClassPath entries). Deliberately not the full resolved classpath: a processor jar
   * shipped inside some unrelated required bundle says nothing about this bundle.
   */
  private fun detectAnnotationProcessors(bundleRoot: Path, ownClasspath: List<String>): List<String> {
    val reasons = mutableListOf<String>()
    if (Files.exists(bundleRoot.resolve(".factorypath")) || Files.exists(bundleRoot.resolve("factorypath.xml"))) {
      reasons += "factorypath file present in bundle root"
    }
    ownClasspath.forEach { entry ->
      val path = Path.of(entry)
      val name = path.fileName?.toString()?.lowercase() ?: ""
      if (name.contains("lombok")) {
        reasons += "lombok detected on classpath ($entry)"
        return@forEach
      }
      if (path.toFile().isFile && name.endsWith(".jar")) {
        runCatching {
          JarFile(path.toFile()).use { jar ->
            val service = jar.getEntry("META-INF/services/javax.annotation.processing.Processor")
            if (service != null) {
              reasons += "annotation processors declared in $entry"
            }
          }
        }
      }
    }
    return reasons
  }

  private companion object {
    val DIAGNOSTIC_PREF_PREFIXES = listOf(
      "org.eclipse.jdt.core.compiler.problem.",
      "org.eclipse.jdt.core.compiler.annotation.",
      "org.eclipse.jdt.core.compiler.taskTag",
      "org.eclipse.jdt.core.compiler.taskPriorities",
      "org.eclipse.jdt.core.compiler.taskCaseSensitive",
      "org.eclipse.jdt.core.compiler.doc.comment.support"
    )
  }
}
