package cn.varsa.pde.resolver.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.Comparator
import java.util.concurrent.TimeUnit
import java.util.jar.Attributes
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import java.util.zip.ZipInputStream
import javax.tools.ToolProvider
import kotlin.io.path.copyTo
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.inputStream
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.outputStream
import kotlin.io.path.relativeTo
import kotlin.io.path.writeText

class DirectApiAnalyzerHarnessTest {
  @Rule
  @JvmField
  val temp = TemporaryFolder()

  @Test
  fun `reports removed public method from generated bundle jars`() {
    val baseline = bundleJar(
      bsn = "org.example.api",
      version = "1.0.0",
      sources = mapOf(
        "org/example/api/Example.java" to """
          package org.example.api;
          public class Example {
            public void kept() {}
            public void removed() {}
          }
        """.trimIndent()
      )
    )
    val current = bundleJar(
      bsn = "org.example.api",
      version = "1.1.0",
      sources = mapOf(
        "org/example/api/Example.java" to """
          package org.example.api;
          public class Example {
            public void kept() {}
          }
        """.trimIndent()
      )
    )

    val report = analyzeThroughEquinox(current = current, baseline = baseline)

    assertRemovedPublicMethodProblem(report, "org.example.api")
    assertEquals(report, ApiAnalysisReportJson.read(temp.root.toPath().resolve("report.json")))
  }

  @Test
  fun `emits zero problems for equivalent generated bundle jars`() {
    val sources = mapOf(
      "org/example/api/Example.java" to """
        package org.example.api;
        public class Example {
          public void kept() {}
        }
      """.trimIndent()
    )
    val baseline = bundleJar("org.example.same", "1.0.0", sources)
    val current = bundleJar("org.example.same", "1.0.0", sources)

    val report = analyzeThroughEquinox(current = current, baseline = baseline)

    assertEquals(emptyList<ApiAnalysisProblem>(), report.problems)
  }

  @Test
  fun `emits zero problems when baseline artifact is an exploded directory`() {
    val sources = mapOf(
      "org/example/api/Example.java" to """
        package org.example.api;
        public class Example {
          public void kept() {}
        }
      """.trimIndent()
    )
    val baseline = bundleJar("org.example.explodedbaseline", "1.0.0", sources, layout = BundleLayout.EXPLODED)
    val current = bundleJar("org.example.explodedbaseline", "1.0.0", sources)

    val report = analyzeThroughEquinox(current = current, baseline = baseline)

    assertTrue("Baseline fixture must be an exploded directory", baseline.path.isDirectory())
    assertEquals(emptyList<ApiAnalysisProblem>(), report.problems)
  }

  @Test
  fun `reports removed public method when baseline artifact is an exploded directory`() {
    val baseline = bundleJar(
      bsn = "org.example.explodedapi",
      version = "1.0.0",
      layout = BundleLayout.EXPLODED,
      sources = mapOf(
        "org/example/explodedapi/Example.java" to """
          package org.example.explodedapi;
          public class Example {
            public void kept() {}
            public void removed() {}
          }
        """.trimIndent()
      )
    )
    val current = bundleJar(
      bsn = "org.example.explodedapi",
      version = "1.1.0",
      sources = mapOf(
        "org/example/explodedapi/Example.java" to """
          package org.example.explodedapi;
          public class Example {
            public void kept() {}
          }
        """.trimIndent()
      )
    )

    val report = analyzeThroughEquinox(current = current, baseline = baseline)

    assertTrue("Baseline fixture must be an exploded directory", baseline.path.isDirectory())
    assertRemovedPublicMethodProblem(report, "org.example.explodedapi")
  }

  @Test
  fun `uses dependency artifact while resolving current bundle`() {
    val dependency = bundleJar(
      bsn = "org.example.dep",
      version = "1.0.0",
      sources = mapOf(
        "org/example/dep/Dep.java" to """
          package org.example.dep;
          public class Dep {}
        """.trimIndent()
      )
    )
    val sources = mapOf(
      "org/example/api/UsesDep.java" to """
        package org.example.api;
        import org.example.dep.Dep;
        public class UsesDep {
          public Dep dep() { return null; }
        }
      """.trimIndent()
    )
    val requireBundle = "org.example.dep;bundle-version=\"[1.0.0,2.0.0)\""
    val baseline = bundleJar("org.example.requires", "1.0.0", sources, requireBundle = requireBundle, classpath = listOf(dependency))
    val current = bundleJar("org.example.requires", "1.1.0", sources, requireBundle = requireBundle, classpath = listOf(dependency))

    val report = analyzeThroughEquinox(current = current, baseline = baseline, dependencies = listOf(dependency))

    assertTrue(report.problems.none { it.category == "component-resolution" })
  }

  @Test
  fun `uses dependency artifact supplied as an exploded directory while resolving current bundle`() {
    val dependency = bundleJar(
      bsn = "org.example.dep",
      version = "1.0.0",
      layout = BundleLayout.EXPLODED,
      sources = mapOf(
        "org/example/dep/Dep.java" to """
          package org.example.dep;
          public class Dep {}
        """.trimIndent()
      )
    )
    val sources = mapOf(
      "org/example/api/UsesDep.java" to """
        package org.example.api;
        import org.example.dep.Dep;
        public class UsesDep {
          public Dep dep() { return null; }
        }
      """.trimIndent()
    )
    val requireBundle = "org.example.dep;bundle-version=\"[1.0.0,2.0.0)\""
    val baseline = bundleJar("org.example.explodedrequires", "1.0.0", sources, requireBundle = requireBundle, classpath = listOf(dependency))
    val current = bundleJar("org.example.explodedrequires", "1.1.0", sources, requireBundle = requireBundle, classpath = listOf(dependency))

    val report = analyzeThroughEquinox(current = current, baseline = baseline, dependencies = listOf(dependency))

    assertTrue("Dependency fixture must be an exploded directory", dependency.path.isDirectory())
    assertTrue(report.problems.none { it.category == "component-resolution" })
  }

  @Test
  fun `uses dependency artifact with nested bundle classpath while resolving current bundle`() {
    val dependency = bundleJar(
      bsn = "org.example.dep",
      version = "1.0.0.v202607011545",
      sources = mapOf(
        "org/example/dep/Dep.java" to """
          package org.example.dep;
          public class Dep {}
        """.trimIndent()
      ),
      nestedClasspath = true
    )
    val sources = mapOf(
      "org/example/api/UsesDep.java" to """
        package org.example.api;
        import org.example.dep.Dep;
        public class UsesDep {
          public Dep dep() { return null; }
        }
      """.trimIndent()
    )
    val requireBundle = "org.example.dep;bundle-version=\"[1.0.0,2.0.0)\""
    val baseline = bundleJar("org.example.requires", "1.0.0", sources, requireBundle = requireBundle, classpath = listOf(dependency))
    val current = bundleJar("org.example.requires", "1.1.0", sources, requireBundle = requireBundle, classpath = listOf(dependency))

    val report = analyzeThroughEquinox(current = current, baseline = baseline, dependencies = listOf(dependency))

    assertTrue(report.problems.none { it.category == "component-resolution" })
  }

  @Test
  fun `uses exploded dependency artifact with nested bundle classpath while resolving current bundle`() {
    val dependency = bundleJar(
      bsn = "org.example.dep",
      version = "1.0.0.v202607011545",
      layout = BundleLayout.EXPLODED,
      sources = mapOf(
        "org/example/dep/Dep.java" to """
          package org.example.dep;
          public class Dep {}
        """.trimIndent()
      ),
      nestedClasspath = true
    )
    val sources = mapOf(
      "org/example/api/UsesDep.java" to """
        package org.example.api;
        import org.example.dep.Dep;
        public class UsesDep {
          public Dep dep() { return null; }
        }
      """.trimIndent()
    )
    val requireBundle = "org.example.dep;bundle-version=\"[1.0.0,2.0.0)\""
    val baseline = bundleJar("org.example.explodednested", "1.0.0", sources, requireBundle = requireBundle, classpath = listOf(dependency))
    val current = bundleJar("org.example.explodednested", "1.1.0", sources, requireBundle = requireBundle, classpath = listOf(dependency))

    val report = analyzeThroughEquinox(current = current, baseline = baseline, dependencies = listOf(dependency))

    assertTrue("Dependency fixture must be an exploded directory", dependency.path.isDirectory())
    assertTrue("Nested classpath jar must exist in exploded dependency", dependency.path.resolve("${dependency.bundleSymbolicName}-classes.jar").isRegularFile())
    assertTrue(report.problems.none { it.category == "component-resolution" })
  }

  @Test
  fun `uses current dependency when reference baseline also contains older dependency`() {
    val oldDependency = bundleJar(
      bsn = "org.example.dep",
      version = "0.9.0",
      sources = mapOf(
        "org/example/dep/Dep.java" to """
          package org.example.dep;
          public class Dep {}
        """.trimIndent()
      )
    )
    val dependency = bundleJar(
      bsn = "org.example.dep",
      version = "1.0.0.v202607011545",
      sources = mapOf(
        "org/example/dep/Dep.java" to """
          package org.example.dep;
          public class Dep {}
        """.trimIndent()
      ),
      nestedClasspath = true
    )
    val sources = mapOf(
      "org/example/api/UsesDep.java" to """
        package org.example.api;
        import org.example.dep.Dep;
        public class UsesDep {
          public Dep dep() { return null; }
        }
      """.trimIndent()
    )
    val requireBundle = "org.example.dep;bundle-version=\"[1.0.0,2.0.0)\""
    val baseline = bundleJar("org.example.requires", "1.0.0", sources, requireBundle = requireBundle, classpath = listOf(dependency))
    val current = bundleJar("org.example.requires", "1.1.0", sources, requireBundle = requireBundle, classpath = listOf(dependency))

    val report = analyzeThroughEquinox(
      current = current,
      baseline = baseline,
      dependencies = listOf(dependency),
      extraBaselineArtifacts = listOf(oldDependency)
    )

    assertTrue(report.problems.none { it.category == "component-resolution" })
  }

  @Test
  fun `does not report false positive component-resolution when singleton dependency version collides across scopes`() {
    // S is singleton:=true. baselineA (the analyzed bundle's baseline release) requires S at
    // v1.0.0 and is supplied only via baselineArtifacts. otherDependencyRequirer is an unrelated
    // bundle that requires S at v2.0.0 and is supplied via dependencyArtifacts (the current/
    // dependency scope's own need for the newer S) -- it stands in for any dependency-scope
    // bundle sharing the batch's dependency artifact set. sharedDependencyArtifacts (including S
    // v2.0.0 and otherDependencyRequirer) is merged into BOTH currentArtifacts and
    // referenceArtifacts, so referenceBaseline ends up holding baselineA + S v1.0.0 (from
    // baselineArtifacts) AND otherDependencyRequirer + S v2.0.0 (from the shared dependency set)
    // all in one OSGi state. Since S is a singleton only one version can resolve there: if v2.0.0
    // wins the slot, baselineA's requirement on S (satisfied only by v1.0.0) spuriously fails to
    // resolve even though v1.0.0 is genuinely present in the analyzer's input.
    val singletonV1 = bundleJar(
      bsn = "org.example.singleton.dep",
      version = "1.0.0",
      sources = mapOf(
        "org/example/singleton/dep/Dep.java" to """
          package org.example.singleton.dep;
          public class Dep {}
        """.trimIndent()
      ),
      singleton = true
    )
    val singletonV2 = bundleJar(
      bsn = "org.example.singleton.dep",
      version = "2.0.0",
      sources = mapOf(
        "org/example/singleton/dep/Dep.java" to """
          package org.example.singleton.dep;
          public class Dep {}
        """.trimIndent()
      ),
      singleton = true
    )
    val sourcesA = mapOf(
      "org/example/singleton/requires/UsesDep.java" to """
        package org.example.singleton.requires;
        import org.example.singleton.dep.Dep;
        public class UsesDep {
          public Dep dep() { return null; }
        }
      """.trimIndent()
    )
    val baselineA = bundleJar(
      "org.example.singleton.requires",
      "1.0.0",
      sourcesA,
      requireBundle = "org.example.singleton.dep;bundle-version=\"[1.0.0,2.0.0)\"",
      classpath = listOf(singletonV1)
    )
    val currentA = bundleJar(
      "org.example.singleton.requires",
      "1.1.0",
      sourcesA,
      requireBundle = "org.example.singleton.dep;bundle-version=\"[2.0.0,3.0.0)\"",
      classpath = listOf(singletonV2)
    )
    val otherDependencyRequirer = bundleJar(
      "org.example.singleton.other",
      "1.0.0",
      mapOf(
        "org/example/singleton/other/UsesDep.java" to """
          package org.example.singleton.other;
          import org.example.singleton.dep.Dep;
          public class UsesDep {
            public Dep dep() { return null; }
          }
        """.trimIndent()
      ),
      requireBundle = "org.example.singleton.dep;bundle-version=\"[2.0.0,3.0.0)\"",
      classpath = listOf(singletonV2)
    )

    val report = analyzeThroughEquinox(
      current = currentA,
      baseline = baselineA,
      dependencies = listOf(singletonV2, otherDependencyRequirer),
      extraBaselineArtifacts = listOf(singletonV1)
    )

    assertTrue(
      "Expected no component-resolution problems, got: ${report.problems}",
      report.problems.none { it.category == "component-resolution" }
    )
  }

  @Test
  fun `analyzes two current bundles inside one analyzer JVM invocation with isolated problem state`() {
    val baselineA = bundleJar(
      bsn = "org.example.batcha",
      version = "1.0.0",
      sources = mapOf(
        "org/example/batcha/Example.java" to """
          package org.example.batcha;
          public class Example {
            public void kept() {}
            public void removedFromA() {}
          }
        """.trimIndent()
      )
    )
    val currentA = bundleJar(
      bsn = "org.example.batcha",
      version = "1.1.0",
      sources = mapOf(
        "org/example/batcha/Example.java" to """
          package org.example.batcha;
          public class Example {
            public void kept() {}
          }
        """.trimIndent()
      )
    )
    val baselineB = bundleJar(
      bsn = "org.example.batchb",
      version = "1.0.0",
      sources = mapOf(
        "org/example/batchb/Example.java" to """
          package org.example.batchb;
          public class Example {
            public void kept() {}
            public void removedFromB() {}
          }
        """.trimIndent()
      )
    )
    val currentB = bundleJar(
      bsn = "org.example.batchb",
      version = "1.1.0",
      sources = mapOf(
        "org/example/batchb/Example.java" to """
          package org.example.batchb;
          public class Example {
            public void kept() {}
          }
        """.trimIndent()
      )
    )

    val reportPathA = temp.root.toPath().resolve("batch-report-a.json")
    val reportPathB = temp.root.toPath().resolve("batch-report-b.json")
    val reports = analyzeBatchThroughEquinox(
      bundles = listOf(currentA, currentB),
      baselines = listOf(baselineA, baselineB),
      outputReportPaths = listOf(reportPathA, reportPathB)
    )

    assertEquals(2, reports.size)
    val (reportA, reportB) = reports

    assertRemovedPublicMethodProblem(reportA, "org.example.batcha")
    assertRemovedPublicMethodProblem(reportB, "org.example.batchb")

    // The whole point of batching is sharing baseline construction across bundles in one JVM;
    // this must not leak BaseApiAnalyzer problem state between the components it analyzed. A
    // problem introduced only in bundle A's delta must never show up in bundle B's report, and
    // vice versa.
    assertTrue(
      "Bundle B's report must not contain problems for bundle A",
      reportB.problems.none { it.bundleSymbolicName == "org.example.batcha" }
    )
    assertTrue(
      "Bundle A's report must not contain problems for bundle B",
      reportA.problems.none { it.bundleSymbolicName == "org.example.batchb" }
    )
    assertTrue(
      "Bundle A's report must not mention bundle B's removed method",
      reportA.problems.none { problem -> problem.messageArguments.any { it.contains("removedFromB") } }
    )
    assertTrue(
      "Bundle B's report must not mention bundle A's removed method",
      reportB.problems.none { problem -> problem.messageArguments.any { it.contains("removedFromA") } }
    )
  }

  @Test
  fun `runtime archive contains analyzer app and provisioned PDE runtime bundles`() {
    val runtimeArchive = analyzerRuntimeArchive()
    assumeTrue(
      "Set PDE_API_ANALYZER_RUNTIME_ARCHIVE or -Dpde.apiAnalyzer.runtime.archive to run the Equinox analyzer harness test",
      runtimeArchive != null
    )

    val root = Files.createTempDirectory(temp.root.toPath(), "analyzer-runtime-layout-")
    extractZip(runtimeArchive!!, root)
    val plugins = root.resolve("plugins")

    assertTrue("Analyzer runtime archive does not contain plugins/: $runtimeArchive", plugins.isDirectory())
    assertTrue("Analyzer runtime archive does not contain analyzer app bundle", findBundle(plugins, "cn.varsa.pde") != null)
    assertTrue("Analyzer runtime archive does not contain Equinox launcher", findBundle(plugins, "org.eclipse.equinox.launcher") != null)
    assertTrue("Analyzer runtime archive does not contain PDE API Tools", findBundle(plugins, "org.eclipse.pde.api.tools") != null)
    assertTrue("Analyzer runtime archive does not contain PDE Core", findBundle(plugins, "org.eclipse.pde.core") != null)
    assertTrue("Analyzer runtime archive does not contain JDT Core", findBundle(plugins, "org.eclipse.jdt.core") != null)
  }

  @Test
  fun `generated runtime bundle list excludes analysis input artifacts`() {
    val current = bundleJar(
      bsn = "org.example.current",
      version = "1.0.0",
      sources = mapOf("org/example/current/Current.java" to "package org.example.current; public class Current {}")
    )
    val baseline = bundleJar(
      bsn = "org.example.baseline",
      version = "1.0.0",
      sources = mapOf("org/example/baseline/Baseline.java" to "package org.example.baseline; public class Baseline {}")
    )
    val dependency = bundleJar(
      bsn = "org.example.dependency",
      version = "1.0.0",
      sources = mapOf("org/example/dependency/Dependency.java" to "package org.example.dependency; public class Dependency {}")
    )

    val runtime = assembleRuntime()
    val bundlesInfo = runtime.config.resolve("org.eclipse.equinox.simpleconfigurator/bundles.info")
    val text = Files.readString(bundlesInfo)

    listOf(current, baseline, dependency).forEach { artifact ->
      assertFalse("Analysis input bundle ${artifact.bundleSymbolicName} must not be in bundles.info", artifact.bundleSymbolicName in text)
      assertFalse("Analysis input path ${artifact.path} must not be in bundles.info", artifact.path.fileName.toString() in text)
    }
    assertFalse("Launcher jar starts Equinox and must not be installed as a configured bundle", "org.eclipse.equinox.launcher," in text)
  }

  /** Batch-of-one convenience wrapper over [analyzeBatchThroughEquinox] for single-bundle tests. */
  private fun analyzeThroughEquinox(
    current: AnalyzerBundleArtifact,
    baseline: AnalyzerBundleArtifact,
    dependencies: List<AnalyzerBundleArtifact> = emptyList(),
    extraBaselineArtifacts: List<AnalyzerBundleArtifact> = emptyList()
  ): ApiAnalysisReport =
    analyzeBatchThroughEquinox(
      bundles = listOf(current),
      baselines = listOf(baseline) + extraBaselineArtifacts,
      outputReportPaths = listOf(temp.root.toPath().resolve("report.json")),
      dependencies = dependencies
    ).single()

  /**
   * Launches a SINGLE analyzer process for every bundle in [bundles] at once, by writing one
   * [BatchApiAnalyzerInput] input file (as the CLI does) instead of one input/process per bundle.
   * Each bundle gets its own report path in [outputReportPaths] (same index correspondence as
   * [bundles]/[baselines]).
   */
  private fun analyzeBatchThroughEquinox(
    bundles: List<AnalyzerBundleArtifact>,
    baselines: List<AnalyzerBundleArtifact>,
    outputReportPaths: List<Path>,
    dependencies: List<AnalyzerBundleArtifact> = emptyList()
  ): List<ApiAnalysisReport> {
    require(bundles.size == outputReportPaths.size) { "Expected one report path per current bundle" }
    val runtime = assembleRuntime()
    val inputPath = temp.root.toPath().resolve("batch-analyzer-input.json")
    inputPath.writeText(
      BatchApiAnalyzerInputJson.write(
        BatchApiAnalyzerInput(
          currentBundles = bundles.zip(outputReportPaths) { bundle, reportPath ->
            CurrentBundleInfo(currentBundle = bundle, outputReportPath = reportPath)
          },
          dependencyArtifacts = dependencies,
          baselineArtifacts = baselines
        )
      )
    )

    val output = runAnalyzerProcess(runtime, inputPath)
    return outputReportPaths.map { reportPath ->
      assertTrue("Analyzer did not write report $reportPath. Output:\n$output", reportPath.exists())
      ApiAnalysisReportJson.read(reportPath)
    }
  }

  private fun runAnalyzerProcess(runtime: RuntimePaths, inputPath: Path): String {
    val process = ProcessBuilder(
      javaExecutable().toString(),
      "-jar", runtime.launcher.toString(),
      "-application", DirectApiAnalyzerApplication.APPLICATION_ID,
      "-data", runtime.workspace.toString(),
      "-configuration", runtime.config.toString(),
      "-consoleLog",
      "--input", inputPath.toString()
    )
      .redirectErrorStream(true)
      .start()
    val output = process.inputStream.bufferedReader().readText()
    assertTrue("Analyzer process timed out. Output:\n$output", process.waitFor(60, TimeUnit.SECONDS))
    assertEquals("Analyzer process failed. Output:\n$output", 0, process.exitValue())
    assertTrue("Analyzer process printed an Equinox framework error. Output:\n$output", "FrameworkEvent ERROR" !in output)
    assertTrue("Analyzer process printed the old shutdown exception. Output:\n$output", "LaunchManager.shutdown" !in output)
    assertTrue("Analyzer process printed the old shutdown exception. Output:\n$output", "DebugPlugin.stop" !in output)
    return output
  }

  private fun assertRemovedPublicMethodProblem(report: ApiAnalysisReport, bsn: String) {
    val problem = report.problems.singleOrNull { problem ->
      problem.category == "compatibility" &&
        problem.messageArguments.any { it.contains("removed") || it.contains("Example") }
    } ?: error("Expected one removed public method compatibility problem in ${report.problems}")
    assertTrue("Problem id must be populated", problem.problemId != 0)
    assertTrue("Problem type must be populated", !problem.problemTypeName.isNullOrBlank())
    // A "removed member" compatibility problem is a binary-only comparison against the baseline:
    // there is no source line in the CURRENT bundle to point at (the member doesn't exist there
    // anymore), so IApiProblem#resourcePath legitimately comes back null for it. The problem type
    // name (the removed member's declaring type) is what identifies the fixture class instead.
    assertTrue("Problem type must identify Example", problem.problemTypeName?.contains("Example") == true)
    assertEquals(bsn, problem.bundleSymbolicName)
    assertEquals("$bsn:1.0.0", problem.baselineComponentId)
    assertEquals("$bsn:1.1.0", problem.currentComponentId)
  }

  private fun assembleRuntime(): RuntimePaths {
    val runtimeArchive = analyzerRuntimeArchive()
    assumeTrue(
      "Set PDE_API_ANALYZER_RUNTIME_ARCHIVE or -Dpde.apiAnalyzer.runtime.archive to run the Equinox analyzer harness test",
      runtimeArchive != null
    )

    val root = Files.createTempDirectory(temp.root.toPath(), "analyzer-runtime-")
    extractZip(runtimeArchive!!, root)
    val plugins = root.resolve("plugins")
    require(plugins.isDirectory()) { "Analyzer runtime archive does not contain a plugins/ directory: $runtimeArchive" }
    createAnalyzerApplicationBundle(plugins.resolve("cn.varsa.pde_1.0.0"))

    ensureConfiguration(root)
    val launcher = findBundle(plugins, "org.eclipse.equinox.launcher")
      ?: error("Analyzer runtime archive does not contain org.eclipse.equinox.launcher: $runtimeArchive")
    return RuntimePaths(root.resolve("config"), root.resolve("workspace"), launcher)
  }

  private fun createAnalyzerApplicationBundle(appDir: Path): Path {
    val classesRoot = Path.of(DirectApiAnalyzerApplication::class.java.protectionDomain.codeSource.location.toURI())
    require(classesRoot.isDirectory()) { "Expected test analyzer classes to be loaded from a directory: $classesRoot" }
    copyDirectory(classesRoot, appDir)

    appDir.resolve("META-INF").createDirectories()
    val manifest = Manifest().apply {
      mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
      mainAttributes.putValue("Bundle-ManifestVersion", "2")
      mainAttributes.putValue("Bundle-SymbolicName", "cn.varsa.pde;singleton:=true")
      mainAttributes.putValue("Bundle-Version", "1.0.0")
      mainAttributes.putValue("Bundle-Name", "pde API Analyzer Test Application")
      mainAttributes.putValue("Bundle-RequiredExecutionEnvironment", "JavaSE-21")
      mainAttributes.putValue("Bundle-ClassPath", (listOf(".") + embeddedApplicationLibraries().map { "lib/${it.name}" }).joinToString(","))
      mainAttributes.putValue(
        "Require-Bundle",
        listOf(
          "org.eclipse.equinox.app",
          "org.eclipse.core.runtime",
          "org.eclipse.core.resources",
          "org.eclipse.core.filesystem",
          "org.eclipse.core.filebuffers",
          "org.eclipse.core.variables",
          "org.eclipse.text",
          "org.eclipse.jdt.core",
          "org.eclipse.jdt.launching",
          "org.eclipse.pde.api.tools"
        ).joinToString(",")
      )
    }
    appDir.resolve("META-INF/MANIFEST.MF").outputStream().use(manifest::write)
    appDir.resolve("plugin.xml").writeText(
      """
        <?xml version="1.0" encoding="UTF-8"?>
        <plugin>
          <extension id="api_analyzer" point="org.eclipse.core.runtime.applications">
            <application>
              <run class="cn.varsa.pde.resolver.api.DirectApiAnalyzerApplication"/>
            </application>
          </extension>
        </plugin>
      """.trimIndent()
    )
    val libDir = appDir.resolve("lib").createDirectories()
    embeddedApplicationLibraries().forEach { jar ->
      jar.copyTo(libDir.resolve(jar.name), overwrite = true)
    }
    return appDir
  }

  private fun readBundleMetadata(path: Path): BundleMetadata? {
    val manifest = if (path.isDirectory()) {
      path.resolve("META-INF/MANIFEST.MF").takeIf { it.isRegularFile() }?.inputStream()?.use(::Manifest)
    } else {
      runCatching { JarFile(path.toFile()).use { it.manifest } }.getOrNull()
    } ?: return null
    val attrs = manifest.mainAttributes
    val bsn = attrs.getValue("Bundle-SymbolicName")?.substringBefore(';')?.trim().orEmpty()
    val version = attrs.getValue("Bundle-Version")?.trim().orEmpty()
    if (bsn.isBlank() || version.isBlank()) return null
    val lazy = attrs.getValue("Bundle-ActivationPolicy")?.substringBefore(';')?.trim() == "lazy"
    return BundleMetadata(bsn, version, lazy)
  }

  private fun copyDirectory(source: Path, target: Path) {
    Files.walk(source).use { stream ->
      stream.forEach { path ->
        val destination = target.resolve(path.relativeTo(source).toString())
        if (path.isDirectory()) {
          destination.createDirectories()
        } else {
          destination.parent.createDirectories()
          path.copyTo(destination, overwrite = true)
        }
      }
    }
  }

  private fun runtimeClasspathJars(): List<Path> = System.getProperty("java.class.path")
    .split(File.pathSeparator)
    .mapNotNull { entry -> entry.takeIf(String::isNotBlank)?.let(Path::of) }
    .filter { it.isRegularFile() && it.name.endsWith(".jar") }

  private fun embeddedApplicationLibraries(): List<Path> = runtimeClasspathJars()
    .filter(::isEmbeddedApplicationLibrary)
    .distinctBy { it.name }

  private fun isEmbeddedApplicationLibrary(path: Path): Boolean {
    val metadata = readBundleMetadata(path)
    if (metadata == null) {
      // pde-resolver carries the JSON contracts the application reads and writes.
      return path.name.startsWith("kotlin-") || path.name.contains("jackson-") || path.name.startsWith("pde-resolver")
    }
    return metadata.bsn in privateApplicationLibraryIds
  }

  private val privateApplicationLibraryIds = setOf(
    "com.fasterxml.jackson.core.jackson-annotations",
    "com.fasterxml.jackson.core.jackson-core",
    "com.fasterxml.jackson.core.jackson-databind",
    "com.fasterxml.jackson.datatype.jackson-datatype-jdk8",
    "com.fasterxml.jackson.datatype.jackson-datatype-jsr310",
    "com.fasterxml.jackson.module.jackson-module-kotlin",
    "org.jetbrains.kotlin.stdlib",
    "org.jetbrains.kotlin.stdlib.jdk7",
    "org.jetbrains.kotlin.stdlib.jdk8"
  )

  private fun analyzerRuntimeArchive(): Path? =
    System.getProperty("pde.apiAnalyzer.runtime.archive")
      ?.takeIf(String::isNotBlank)
      ?.let(Path::of)
      ?: System.getenv("PDE_API_ANALYZER_RUNTIME_ARCHIVE")
        ?.takeIf(String::isNotBlank)
        ?.let(Path::of)

  private fun extractZip(zip: Path, destination: Path) {
    ZipInputStream(zip.inputStream()).use { input ->
      generateSequence { input.nextEntry }.forEach { entry ->
        val output = destination.resolve(entry.name).normalize()
        require(output.startsWith(destination)) { "Runtime zip entry escapes destination: ${entry.name}" }
        if (entry.isDirectory) {
          output.createDirectories()
        } else {
          output.parent.createDirectories()
          output.outputStream().use { input.copyTo(it) }
        }
        input.closeEntry()
      }
    }
  }

  private fun ensureConfiguration(runtimeRoot: Path) {
    val configDir = runtimeRoot.resolve("config").createDirectories()
    val bundlesInfo = configDir.resolve("org.eclipse.equinox.simpleconfigurator/bundles.info")
    bundlesInfo.parent.createDirectories()
    writeBundlesInfo(bundlesInfo, runtimeRoot.resolve("plugins"))
    writeConfigIni(configDir.resolve("config.ini"), runtimeRoot, bundlesInfo)
    runtimeRoot.resolve("workspace").createDirectories()
  }

  private fun writeConfigIni(configIni: Path, runtimeRoot: Path, bundlesInfo: Path) {
    val framework = findBundle(runtimeRoot.resolve("plugins"), "org.eclipse.osgi")
      ?: throw IOException("Unable to locate org.eclipse.osgi in ${runtimeRoot.resolve("plugins")}")
    val osgiBundles = buildList {
      add("org.eclipse.equinox.simpleconfigurator@1:start")
      if (findBundle(runtimeRoot.resolve("plugins"), "org.apache.felix.scr") != null) {
        add("org.apache.felix.scr@2:start")
      }
    }.joinToString(",")
    configIni.writeText(
      listOf(
        "#Configuration File",
        "eclipse.application=${DirectApiAnalyzerApplication.APPLICATION_ID}",
        "eclipse.p2.data.area=@config.dir/.p2",
        "org.eclipse.equinox.simpleconfigurator.configUrl=${bundlesInfo.toUri()}",
        "org.eclipse.update.reconcile=false",
        "osgi.bundles=$osgiBundles",
        "osgi.bundles.defaultStartLevel=4",
        "osgi.configuration.cascaded=false",
        "osgi.framework=${framework.toUri()}",
        "osgi.install.area=${runtimeRoot.toUri()}"
      ).joinToString(System.lineSeparator()) + System.lineSeparator(),
      StandardCharsets.UTF_8
    )
  }

  // Marks bundles started as the CLI does (writeEquinoxAppBundlesInfo in pde-launch-engine): lazy bundles keep
  // their activation policy, so the framework stops the bundles in dependency order at shutdown.
  private fun writeBundlesInfo(bundlesInfo: Path, plugins: Path) {
    val entries = Files.list(plugins).use { stream ->
      stream
        .map { path -> readBundleMetadata(path)?.let { metadata -> BundleEntry(metadata.bsn, metadata.version, bundleLocation(path), started = !metadata.lazy || metadata.bsn == "org.eclipse.core.runtime") } }
        .filter { it != null }
        .map { it!! }
        .filter { it.bsn != "org.eclipse.equinox.launcher" }
        .sorted(Comparator.comparing(BundleEntry::bsn))
        .toList()
    }
    bundlesInfo.writeText(
      (listOf("#version=1") + entries.map { "${it.bsn},${it.version},${it.location},4,${it.started}" })
        .joinToString(System.lineSeparator()) + System.lineSeparator(),
      StandardCharsets.UTF_8
    )
  }

  private fun bundleLocation(path: Path): String {
    val uri = path.toUri().toString()
    return if (path.isDirectory() && !uri.endsWith("/")) "$uri/" else uri
  }

  private fun findBundle(plugins: Path, bsn: String): Path? = Files.list(plugins).use { stream ->
    stream.filter { readBundleMetadata(it)?.bsn == bsn }.findFirst().orElse(null)
  }

  private fun javaExecutable(): Path = Path.of(System.getProperty("java.home"), "bin", if (System.getProperty("os.name").startsWith("Windows")) "java.exe" else "java")

  private fun bundleJar(
    bsn: String,
    version: String,
    sources: Map<String, String>,
    requireBundle: String? = null,
    classpath: List<AnalyzerBundleArtifact> = emptyList(),
    nestedClasspath: Boolean = false,
    layout: BundleLayout = BundleLayout.PACKED,
    singleton: Boolean = false
  ): AnalyzerBundleArtifact {
    val dir = Files.createTempDirectory(temp.root.toPath(), "${bsn.replace('.', '-')}-${version.replace('.', '-')}-")
    val classes = dir.resolve("classes")
    Files.createDirectories(classes)
    sources.forEach { (relative, content) ->
      val file = dir.resolve("src").resolve(relative)
      Files.createDirectories(file.parent)
      Files.writeString(file, content)
    }
    compileJava(dir.resolve("src"), classes, javacClasspath(classpath))
    val artifact = when (layout) {
      BundleLayout.PACKED -> dir.resolve("$bsn-$version.jar").also { writeBundleJar(it, classes, bsn, version, requireBundle, nestedClasspath, singleton) }
      BundleLayout.EXPLODED -> dir.resolve("$bsn-$version").also { writeBundleDirectory(it, classes, bsn, version, requireBundle, nestedClasspath, singleton) }
    }
    return AnalyzerBundleArtifact(bsn, version, artifact)
  }

  private fun compileJava(sourceRoot: Path, outputRoot: Path, classpath: List<Path>) {
    val sources = Files.walk(sourceRoot).use { stream ->
      stream.filter { Files.isRegularFile(it) && it.toString().endsWith(".java") }.map { it.toString() }.toList()
    }
    val compiler = ToolProvider.getSystemJavaCompiler() ?: error("JDK compiler is required for analyzer harness tests")
    val args = mutableListOf("-d", outputRoot.toString())
    if (classpath.isNotEmpty()) {
      args += listOf("-classpath", classpath.joinToString(File.pathSeparator) { it.toString() })
    }
    args += sources
    val exit = compiler.run(null, null, null, *args.toTypedArray())
    check(exit == 0) { "javac failed with exit code $exit" }
  }

  private fun javacClasspath(artifacts: List<AnalyzerBundleArtifact>): List<Path> = artifacts.flatMap { artifact ->
    val nestedClassesJar = if (artifact.path.isDirectory()) {
      artifact.path.resolve("${artifact.bundleSymbolicName}-classes.jar")
    } else {
      artifact.path.parent.resolve("${artifact.bundleSymbolicName}-classes.jar")
    }
    if (nestedClassesJar.isRegularFile()) listOf(artifact.path, nestedClassesJar) else listOf(artifact.path)
  }

  private fun writeBundleJar(path: Path, classes: Path, bsn: String, version: String, requireBundle: String?, nestedClasspath: Boolean, singleton: Boolean = false) {
    val nestedJar = path.parent.resolve("$bsn-classes.jar")
    if (nestedClasspath) {
      writeClassesJar(nestedJar, classes)
    }
    val manifest = bundleManifest(bsn, version, requireBundle, if (nestedClasspath) nestedJar.name else ".", singleton)
    JarOutputStream(path.outputStream(), manifest).use { jar ->
      if (nestedClasspath) {
        jar.putNextEntry(JarEntry(nestedJar.name))
        nestedJar.inputStream().use { it.copyTo(jar) }
        jar.closeEntry()
      } else {
        addClassesToJar(jar, classes)
      }
    }
  }

  private fun writeBundleDirectory(path: Path, classes: Path, bsn: String, version: String, requireBundle: String?, nestedClasspath: Boolean, singleton: Boolean = false) {
    path.resolve("META-INF").createDirectories()
    val nestedJar = path.resolve("$bsn-classes.jar")
    val manifest = bundleManifest(bsn, version, requireBundle, if (nestedClasspath) nestedJar.name else ".", singleton)
    path.resolve("META-INF/MANIFEST.MF").outputStream().use(manifest::write)
    if (nestedClasspath) {
      writeClassesJar(nestedJar, classes)
    } else {
      copyDirectory(classes, path)
    }
  }

  private fun bundleManifest(bsn: String, version: String, requireBundle: String?, bundleClasspath: String, singleton: Boolean = false): Manifest = Manifest().apply {
    mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
    mainAttributes.putValue("Bundle-ManifestVersion", "2")
    mainAttributes.putValue("Bundle-SymbolicName", if (singleton) "$bsn;singleton:=true" else bsn)
    mainAttributes.putValue("Bundle-Version", version)
    mainAttributes.putValue("Bundle-Name", bsn)
    mainAttributes.putValue("Bundle-ClassPath", bundleClasspath)
    mainAttributes.putValue("Export-Package", "$bsn;version=\"$version\"")
    requireBundle?.let { mainAttributes.putValue("Require-Bundle", it) }
  }

  private fun writeClassesJar(path: Path, classes: Path) {
    JarOutputStream(path.outputStream()).use { jar ->
      addClassesToJar(jar, classes)
    }
  }

  private fun addClassesToJar(jar: JarOutputStream, classes: Path) {
    Files.walk(classes).use { stream ->
      stream.filter { it.isRegularFile() }.sorted().forEach { file ->
        val entry = classes.relativize(file).toString().replace('\\', '/')
        jar.putNextEntry(JarEntry(entry))
        file.inputStream().use { it.copyTo(jar) }
        jar.closeEntry()
      }
    }
  }

  private data class RuntimePaths(val config: Path, val workspace: Path, val launcher: Path)
  private data class BundleMetadata(val bsn: String, val version: String, val lazy: Boolean)
  private data class BundleEntry(val bsn: String, val version: String, val location: String, val started: Boolean)
  private enum class BundleLayout { PACKED, EXPLODED }
}
