package cn.varsa.pde.launch

import cn.varsa.pde.resolver.cli.PdeRuntime
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.Attributes
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RuntimesCommandTest {
  @get:Rule val failOnJvmExit = FailOnJvmExitRule()
  @get:Rule val tmp = TemporaryFolder()

  private lateinit var runtime: PdeRuntime
  private var lookups = 0
  private val savedProvider = RuntimesCommand.runtimeProvider
  private var savedRootProperty: String? = null

  @Before
  fun setUp() {
    runtime = PdeRuntime(tmp.root.toPath().resolve("runtimes"), "1.2.3")
    RuntimesCommand.runtimeProvider = { lookups++; runtime }
    // `pde format` resolves the runtime itself (PdeRuntime.current()); point it at the same empty root.
    savedRootProperty = System.getProperty(PdeRuntime.ROOT_PROPERTY)
    System.setProperty(PdeRuntime.ROOT_PROPERTY, runtime.root.toString())
  }

  @After
  fun tearDown() {
    RuntimesCommand.runtimeProvider = savedProvider
    if (savedRootProperty == null) System.clearProperty(PdeRuntime.ROOT_PROPERTY) else System.setProperty(PdeRuntime.ROOT_PROPERTY, savedRootProperty!!)
  }

  @Test
  fun `install --from installs a local archive and status reports it`() {
    val archive = writeFakeRuntimeArchive(tmp.root.toPath().resolve("pde-runtime-1.2.3.zip"), "1.2.3")

    val install = run("runtimes", "install", "--from", archive.toString())
    assertEquals(0, install.exit, install.err)
    assertContains(install.out, "Installed pde runtime 1.2.3")
    assertNotNull(runtime.installed())

    val status = run("runtimes", "status")
    assertEquals(0, status.exit)
    assertContains(status.out, "installed (")
    assertContains(status.out, runtime.installDir.toString())
  }

  @Test
  fun `install skips an installed runtime unless forced`() {
    val archive = writeFakeRuntimeArchive(tmp.root.toPath().resolve("pde-runtime-1.2.3.zip"), "1.2.3")
    run("runtimes", "install", "--from", archive.toString())

    assertContains(run("runtimes", "install", "--from", archive.toString()).out, "already installed")
    assertContains(run("runtimes", "install", "--from", archive.toString(), "--force").out, "Installed pde runtime 1.2.3")
  }

  @Test
  fun `install --from refuses a sha256 mismatch`() {
    val archive = writeFakeRuntimeArchive(tmp.root.toPath().resolve("pde-runtime-1.2.3.zip"), "1.2.3")
    Files.writeString(tmp.root.toPath().resolve("pde-runtime-1.2.3.zip.sha256"), "${"f".repeat(64)}  pde-runtime-1.2.3.zip\n")

    val result = run("runtimes", "install", "--from", archive.toString())

    assertEquals(1, result.exit)
    assertContains(result.err, "sha256 mismatch")
    assertNull(runtime.installed())
  }

  @Test
  fun `install --from refuses the runtime of another pde version`() {
    val archive = writeFakeRuntimeArchive(tmp.root.toPath().resolve("pde-runtime-2.0.0.zip"), "2.0.0")

    val result = run("runtimes", "install", "--from", archive.toString())

    assertEquals(1, result.exit)
    assertContains(result.err, "2.0.0")
    assertContains(result.err, "1.2.3")
    assertNull(runtime.installed())
  }

  @Test
  fun `status without a runtime names the install command and exits 1`() {
    val status = run("runtimes", "status")
    assertEquals(1, status.exit)
    assertContains(status.out, "not installed")
    assertContains(status.out, "pde runtimes install")
  }

  @Test
  fun `remove deletes the installed runtime`() {
    run("runtimes", "install", "--from", writeFakeRuntimeArchive(tmp.root.toPath().resolve("r.zip"), "1.2.3").toString())

    val result = run("runtimes", "remove")

    assertEquals(0, result.exit)
    assertNull(runtime.installed())
    assertContains(run("runtimes", "remove").out, "No pde runtime 1.2.3 installed")
  }

  @Test
  fun `each optional command fails with the install hint when the runtime is missing`() {
    val config = tmp.root.toPath().resolve("pde.yaml").also { Files.writeString(it, "bundles: []\n") }
    val commands = listOf(
      listOf("api-baseline", "check", "--config", config.toString()),
      listOf("jdt-workspace", "init", "--config", config.toString()),
      listOf("jdt-workspace", "build", "--output-root", tmp.root.toPath().resolve("out").toString()),
      listOf("lsp", "init", "--config", config.toString()),
      listOf("lsp", "run", "--config", config.toString()),
      listOf("format", "check", "--in", Files.writeString(tmp.root.toPath().resolve("A.java"), "class A {}\n").toString())
    )
    commands.forEach { command ->
      val result = run(*command.toTypedArray())
      assertEquals(2, result.exit, "exit code of pde ${command.take(2).joinToString(" ")}: ${result.err}")
      assertContains(result.err, "pde runtimes install", message = "pde ${command.take(2).joinToString(" ")}")
      assertContains(result.err, "'pde ${if (command[0] == "format") "format" else command.take(2).joinToString(" ")}'")
    }
  }

  @Test
  fun `help of an optional command works without the runtime`() {
    val result = run("jdt-workspace", "init", "--help")
    assertNotEquals(2, result.exit)
    assertFalse(result.err.contains("pde runtimes install"))
  }

  @Test
  fun `format with an explicit eclipse home does not need the runtime`() {
    val eclipseHome = tmp.newFolder("eclipse").toPath()
    val result = runCatching {
      run("format", "check", "--eclipse-home", eclipseHome.toString(), "--in", Files.writeString(tmp.root.toPath().resolve("B.java"), "class B {}\n").toString())
    }
    // The empty eclipse home fails later ("No Eclipse jars found"), but not with the runtime hint.
    result.getOrNull()?.let { assertFalse(it.err.contains("pde runtimes install")) }
  }

  @Test
  fun `core commands do not look for the runtime`() {
    val missing = tmp.root.toPath().resolve("missing").resolve("pde.yaml").toString()
    val commands = listOf(
      listOf("fetch-jars", "--config", missing),
      listOf("target", "install", "--config", missing),
      listOf("compile", "--config", missing),
      listOf("run", "--config", missing),
      listOf("test", "--config", missing),
      listOf("prepare-run", "--config", missing)
    )
    commands.forEach { command ->
      val result = run(*command.toTypedArray())
      assertFalse(result.err.contains("pde runtimes install"), "pde ${command.joinToString(" ")}: ${result.err}")
    }
    assertEquals(0, lookups, "core commands consulted the pde runtime")
    assertFalse(Files.exists(runtime.root), "core commands created the runtimes root")
  }

  @Test
  fun `runtimes group is listed in the top-level help next to target`() {
    val help = run("--help").out
    val lines = help.lines()
    val target = lines.indexOfFirst { it.startsWith("├── target ") }
    val runtimes = lines.indexOfFirst { it.startsWith("├── runtimes ") }
    assertTrue(target >= 0 && runtimes > target, help)
    assertTrue(lines.any { it.startsWith("│   ├── install ") && it.contains("GitHub release") }, help)
  }

  private data class Result(val exit: Int, val out: String, val err: String)

  private fun run(vararg args: String): Result {
    val out = ByteArrayOutputStream()
    val err = ByteArrayOutputStream()
    val savedOut = System.out
    val savedErr = System.err
    System.setOut(PrintStream(out, true))
    System.setErr(PrintStream(err, true))
    val exit = try {
      runPde(arrayOf(*args))
    } finally {
      System.setOut(savedOut)
      System.setErr(savedErr)
    }
    return Result(exit, out.toString(), err.toString())
  }

  private fun writeFakeRuntimeArchive(archive: Path, version: String): Path {
    ZipOutputStream(Files.newOutputStream(archive)).use { zip ->
      zip.putNextEntry(ZipEntry(PdeRuntime.PROPERTIES_FILE))
      zip.write("version=$version\n".toByteArray())
      zip.closeEntry()
      listOf("org.eclipse.osgi" to "3.22.0", "org.eclipse.equinox.launcher" to "1.6.900").forEach { (bsn, bundleVersion) ->
        zip.putNextEntry(ZipEntry("plugins/${bsn}_$bundleVersion.jar"))
        val manifest = Manifest().apply {
          mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
          mainAttributes.putValue("Bundle-SymbolicName", bsn)
          mainAttributes.putValue("Bundle-Version", bundleVersion)
        }
        val bytes = ByteArrayOutputStream()
        JarOutputStream(bytes, manifest).use { }
        zip.write(bytes.toByteArray())
        zip.closeEntry()
      }
    }
    return archive
  }
}
