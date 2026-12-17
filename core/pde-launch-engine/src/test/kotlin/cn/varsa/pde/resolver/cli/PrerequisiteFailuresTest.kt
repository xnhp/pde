package cn.varsa.pde.resolver.cli

import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger
import kotlin.io.path.appendText
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A command that can't run because another command has to run first fails with a non-zero exit code,
 * and its message names that command.
 */
class PrerequisiteFailuresTest {
  @Rule @JvmField val tmp = TemporaryFolder()

  private val runTargetInstall = "Run 'pde target install' first."
  private val runCompile = "Run 'pde compile' first."
  private val runInitConfig = "run 'pde init-config' first."

  @Test
  fun `compile without an installed target fails and names pde target install`() {
    val config = configWithoutTarget(compiledBundle())
    val (exit, output) = capture { compileMain(arrayOf("--config", config.toString())) }
    assertEquals(2, exit)
    assertTrue(output.contains("target profile registry does not exist"), output)
    assertTrue(output.contains(runTargetInstall), output)
  }

  @Test
  fun `compile without a config fails and names pde init-config`() {
    val (exit, output) = capture { compileMain(emptyArray()) }
    assertEquals(2, exit)
    assertTrue(output.contains(runInitConfig), output)
  }

  @Test
  fun `compile logs the failure hint of a workspace bundle that fails to compile`() {
    val baseDir = tmp.newFolder("cfg").toPath()
    val bundle = bundleWithSources()
    bundle.resolve("src/Foo.java").writeText("public class Foo { void broken() { int x = ; } }")
    createProfileWithFramework(baseDir)
    val config = writeConfigFile(baseDir, bundle)
    val hinted = mutableListOf<Path>()

    val (exit, output) = capture {
      compileMain(arrayOf("--config", config.toString())) { path ->
        hinted.add(path)
        "no fetched jars in lib. Run 'pde fetch-jars' first."
      }
    }

    assertEquals(1, exit)
    assertEquals(listOf(bundle.toAbsolutePath().normalize()), hinted.map { it.toAbsolutePath().normalize() })
    assertTrue(output.contains("org.example.test: no fetched jars in lib. Run 'pde fetch-jars' first."), output)
  }

  @Test
  fun `prepare-run without an installed target fails and names pde target install`() {
    val config = withLaunch(configWithoutTarget(compiledBundle()))
    val (exit, output) = capture {
      prepareRunMain(arrayOf("--config", config.toString(), "--output", tmp.newFolder("out").toString()))
    }
    assertEquals(2, exit)
    assertTrue(output.contains(runTargetInstall), output)
  }

  @Test
  fun `prepare-run of a bundle that was never compiled fails and names pde compile`() {
    val config = withLaunch(configWithTarget(bundleWithSources()))
    val (exit, output) = capture {
      prepareRunMain(arrayOf("--config", config.toString(), "--output", tmp.newFolder("out").toString()))
    }
    assertEquals(1, exit)
    assertTrue(output.contains("No compiled classes found for workspace bundle(s) org.example.test"), output)
    assertTrue(output.contains(runCompile), output)
  }

  @Test
  fun `prepare-run of a bundle with an empty output directory fails and names pde compile`() {
    val bundle = bundleWithSources()
    bundle.resolve("bin").createDirectories()
    val config = withLaunch(configWithTarget(bundle))
    val (exit, output) = capture {
      prepareRunMain(arrayOf("--config", config.toString(), "--output", tmp.newFolder("out").toString()))
    }
    assertEquals(1, exit)
    assertTrue(output.contains("No compiled classes found for workspace bundle org.example.test"), output)
    assertTrue(output.contains(runCompile), output)
  }

  @Test
  fun `prepare-run of a compiled bundle passes the compiled-classes check`() {
    val config = withLaunch(configWithTarget(compiledBundle()))
    val (exit, output) = capture {
      prepareRunMain(arrayOf("--config", config.toString(), "--output", tmp.newFolder("out").toString()))
    }
    assertEquals(0, exit, output)
  }

  @Test
  fun `run of a bundle that was never compiled fails and names pde compile`() {
    val config = withLaunch(configWithTarget(bundleWithSources()))
    val error = assertFailsWith<RuntimeException> { capture { launchMain(arrayOf("--config", config.toString())) } }
    assertTrue(error.message.orEmpty().contains(runCompile), error.message)
  }

  @Test
  fun `run without an installed target fails and names pde target install before pde compile`() {
    val config = withLaunch(configWithoutTarget(bundleWithSources()))
    val error = assertFailsWith<IllegalStateException> { capture { launchMain(arrayOf("--config", config.toString())) } }
    assertTrue(error.message.orEmpty().contains(runTargetInstall), error.message)
  }

  @Test
  fun `run without a config fails and names pde init-config`() {
    val (exit, output) = capture { launchMain(emptyArray()) }
    assertEquals(2, exit)
    assertTrue(output.contains(runInitConfig), output)
  }

  @Test
  fun `run of a config without launches fails`() {
    val config = configWithTarget(compiledBundle())
    val (exit, output) = capture { launchMain(arrayOf("--config", config.toString())) }
    assertEquals(2, exit)
    assertTrue(output.contains("No launches defined"), output)
  }

  @Test
  fun `test of a bundle that was never compiled fails and names pde compile`() {
    val config = configWithTarget(bundleWithSources())
    config.appendText(
      "\n" + """
        tests:
          - name: t
            testPluginName: org.example.test
            className: Foo
      """.trimIndent() + "\n"
    )
    val (exit, output) = capture { launchMain(arrayOf("test", "--config", config.toString(), "--quiet")) }
    assertEquals(2, exit)
    assertTrue(output.contains(runCompile), output)
  }

  @Test
  fun `test without a config fails and names pde init-config`() {
    val (exit, output) = capture { launchMain(arrayOf("test")) }
    assertEquals(2, exit)
    assertTrue(output.contains(runInitConfig), output)
  }

  @Test
  fun `api-baseline check without an installed target fails and names pde target install`() {
    val config = configWithoutTarget(compiledBundle())
    var analyzerRuns = 0
    val (exit, output) = capture {
      apiBaselineCheckMain(
        args = arrayOf("--config", config.toString(), "--legacy"),
        analyzerRuntimeResolver = { null },
        analyzerRunner = { analyzerRuns++; 0 }
      )
    }
    assertEquals(2, exit)
    assertEquals(0, analyzerRuns)
    assertTrue(output.contains(runTargetInstall), output)
  }

  @Test
  fun `jdt-workspace init without an installed target fails and names pde target install`() {
    val config = configWithoutTarget(compiledBundle())
    var equinoxRuns = 0
    val (exit, output) = capture {
      workspaceSetupMain(
        args = arrayOf("--config", config.toString(), "--output-root", tmp.newFolder("jdt").toString()),
        equinoxRuntimeResolver = { null },
        equinoxAppRunner = { equinoxRuns++; 0 }
      )
    }
    assertEquals(2, exit)
    assertEquals(0, equinoxRuns)
    assertTrue(output.contains(runTargetInstall), output)
  }

  @Test
  fun `target inspect without an installed target fails and names pde target install`() {
    val config = configWithoutTarget(compiledBundle())
    val (exit, output) = capture { targetInspectProfileMain(arrayOf("--config", config.toString())) }
    assertEquals(2, exit)
    assertTrue(output.contains(runTargetInstall), output)
  }

  @Test
  fun `target inspect of a profile without snapshots fails and names pde target install`() {
    val baseDir = tmp.newFolder("cfg").toPath()
    val registry = createProfileWithFramework(baseDir)
    Files.delete(registry.resolve("1.profile"))
    val config = writeConfigFile(baseDir, compiledBundle())
    val (exit, output) = capture { targetInspectSnapshotsMain(arrayOf("--config", config.toString())) }
    assertEquals(2, exit)
    assertTrue(output.contains("No profile snapshots found"), output)
    assertTrue(output.contains(runTargetInstall), output)
  }

  @Test
  fun `target health without a bundle pool names pde target install`() {
    val config = configWithMissingBundlePool()
    val (exit, output) = capture { targetHealthMain(arrayOf("--config", config.toString())) }
    assertEquals(1, exit)
    assertTrue(output.contains("Bundle pool does not exist"), output)
    assertTrue(output.contains(runTargetInstall), output)
  }

  @Test
  fun `target repair without a bundle pool fails and names pde target install`() {
    val config = configWithMissingBundlePool()
    val bundlePool = config.parent.resolve("bundle-pool")

    val (quarantineExit, quarantineOutput) = capture { targetRepairQuarantineMain(arrayOf("--config", config.toString())) }
    assertEquals(2, quarantineExit)
    assertTrue(quarantineOutput.contains(runTargetInstall), quarantineOutput)

    val (rebuildExit, rebuildOutput) = capture { targetRepairRebuildIndexMain(arrayOf("--config", config.toString())) }
    assertEquals(2, rebuildExit)
    assertTrue(rebuildOutput.contains(runTargetInstall), rebuildOutput)
    assertFalse(Files.exists(bundlePool), "rebuild-index must not create the missing bundle pool")
  }

  /** A config whose target profile exists, with [bundle] as its only workspace bundle. */
  private fun configWithTarget(bundle: Path): Path {
    val baseDir = tmp.newFolder().toPath()
    createProfileWithFramework(baseDir)
    return writeConfigFile(baseDir, bundle)
  }

  /** A config whose target profile was never installed, with [bundle] as its only workspace bundle. */
  private fun configWithoutTarget(bundle: Path): Path = writeConfigFile(tmp.newFolder().toPath(), bundle)

  private fun configWithMissingBundlePool(): Path {
    val baseDir = tmp.newFolder().toPath()
    return baseDir.resolve("pde.yaml").apply {
      writeText(
        """
          target:
            bundlePool: bundle-pool
          bundles: []
        """.trimIndent()
      )
    }
  }

  private fun withLaunch(config: Path): Path = config.apply {
    appendText(
      "\n" + """
        launches:
          - name: app
            application: org.example.app
      """.trimIndent() + "\n"
    )
  }

  /** A workspace bundle with a Java source and the build.properties that declares it, not compiled. */
  private fun bundleWithSources(): Path {
    val bundle = tmp.newFolder().toPath().resolve("org.example.test").createDirectories()
    bundle.resolve("META-INF").createDirectories().resolve("MANIFEST.MF").writeText(
      """
        Manifest-Version: 1.0
        Bundle-ManifestVersion: 2
        Bundle-SymbolicName: org.example.test
        Bundle-Version: 1.0.0
        Bundle-ClassPath: .
      """.trimIndent() + "\n"
    )
    bundle.resolve("build.properties").writeText("source.. = src/\noutput.. = bin/\n")
    bundle.resolve("src").createDirectories().resolve("Foo.java").writeText("public class Foo {}")
    return bundle
  }

  private fun compiledBundle(): Path = bundleWithSources().apply {
    resolve("bin").createDirectories().resolve("Foo.class").writeText("")
  }

  /** Runs [block] and returns its result with everything it logged at SEVERE or wrote to stdout/stderr. */
  private fun <T> capture(block: () -> T): Pair<T, String> {
    val logger = Logger.getLogger("pde-launch-engine")
    val records = StringBuilder()
    val handler = object : Handler() {
      override fun publish(record: LogRecord) {
        if (record.level.intValue() >= Level.SEVERE.intValue()) records.append(record.message).append('\n')
      }

      override fun flush() {}

      override fun close() {}
    }
    val out = ByteArrayOutputStream()
    val savedOut = System.out
    val savedErr = System.err
    logger.addHandler(handler)
    System.setOut(PrintStream(out))
    System.setErr(PrintStream(out))
    try {
      val result = block()
      return result to records.toString() + out.toString()
    } finally {
      logger.removeHandler(handler)
      System.setOut(savedOut)
      System.setErr(savedErr)
    }
  }
}
