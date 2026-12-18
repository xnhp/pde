package cn.varsa.pde.launch

import cn.varsa.pde.resolver.cli.PdeRuntime
import cn.varsa.pde.resolver.cli.PinnedBundle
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
  private lateinit var appBundle: Path
  private val pins = listOf("org.eclipse.osgi_3.22.0.jar", "org.eclipse.equinox.launcher_1.6.900.jar").map(::PinnedBundle)
  /** The target definitions the p2 installer stand-in was given, and the exit code it returns. */
  private val installRequests = mutableListOf<String>()
  private var installerExit = 0
  private var lookups = 0
  private val savedProvider = RuntimesCommand.runtimeProvider
  private var savedRootProperty: String? = null

  @Before
  fun setUp() {
    appBundle = tmp.root.toPath().resolve("lib/pde-runtime/cn.varsa.pde-1.0.0.jar").also {
      Files.createDirectories(it.parent)
      Files.write(it, bundleJar("cn.varsa.pde", "1.0.0"))
    }
    val installer = PdeRuntime.P2Installer { request, log ->
      installRequests += Files.readString(request.targetDefinition)
      log("p2 installer running")
      val plugins = Files.createDirectories(request.bundlePool.resolve("plugins"))
      if (installerExit == 0) pins.forEach { Files.write(plugins.resolve(it.fileName), bundleJar(it.bsn, it.version)) }
      installerExit
    }
    runtime = PdeRuntime(tmp.root.toPath().resolve("runtimes"), "1.2.3", pins, appBundle, installer)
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
  fun `install --from refuses an archive missing a pinned bundle`() {
    val archive = writeFakeRuntimeArchive(tmp.root.toPath().resolve("pde-runtime-1.2.3.zip"), "1.2.3", bundles = pins.drop(1))

    val result = run("runtimes", "install", "--from", archive.toString())

    assertEquals(1, result.exit)
    assertContains(result.err, pins.first().fileName)
    assertNull(runtime.installed())
  }

  @Test
  fun `install installs the pins from Eclipse's p2 repository by default`() {
    val result = run("runtimes", "install")

    assertEquals(0, result.exit, result.err)
    assertContains(result.out, "from ${PdeRuntime.DEFAULT_REPOSITORY}")
    assertContains(result.out, "  p2 installer running")
    assertContains(result.out, "Installed pde runtime 1.2.3 (3 bundles)")
    assertContains(installRequests.single(), """<repository location="${PdeRuntime.DEFAULT_REPOSITORY}"/>""")
    assertNotNull(runtime.installed())
  }

  @Test
  fun `install --repository uses a mirror`() {
    val result = run("runtimes", "install", "--repository", "https://mirror.example/eclipse/2024-12")

    assertEquals(0, result.exit, result.err)
    assertContains(installRequests.single(), """<repository location="https://mirror.example/eclipse/2024-12"/>""")
  }

  @Test
  fun `a failing install names the repository it tried and exits 1`() {
    installerExit = 2

    val result = run("runtimes", "install", "--repository=https://unreachable.example/p2")

    assertEquals(1, result.exit)
    assertContains(result.err, "https://unreachable.example/p2")
    assertNull(runtime.installed())
    assertContains(run("runtimes", "status").out, "pde runtimes install")
  }

  @Test
  fun `install takes either --from or --repository`() {
    val result = run("runtimes", "install", "--from", "a.zip", "--repository", "https://mirror.example")
    assertEquals(2, result.exit)
    assertContains(result.err, "exclude each other")
  }

  @Test
  fun `status of a runtime that does not fit this pde asks for a reinstall`() {
    run("runtimes", "install", "--from", writeFakeRuntimeArchive(tmp.root.toPath().resolve("r.zip"), "1.2.3").toString())
    Files.write(appBundle, bundleJar("cn.varsa.pde", "1.0.1"))

    val status = run("runtimes", "status")

    assertEquals(1, status.exit)
    assertContains(status.out, "not usable")
    assertContains(status.out, "pde runtimes install --force")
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
    assertTrue(lines.any { it.startsWith("│   ├── install ") && it.contains("p2 repository") }, help)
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

  /** A runtime archive as runtimeDist builds it: [bundles], the app bundle and pde-runtime.properties. */
  private fun writeFakeRuntimeArchive(archive: Path, version: String, bundles: List<PinnedBundle> = pins): Path {
    ZipOutputStream(Files.newOutputStream(archive)).use { zip ->
      zip.putNextEntry(ZipEntry(PdeRuntime.PROPERTIES_FILE))
      zip.write("version=$version\n".toByteArray())
      zip.closeEntry()
      bundles.forEach { pin ->
        zip.putNextEntry(ZipEntry("plugins/${pin.fileName}"))
        zip.write(bundleJar(pin.bsn, pin.version))
        zip.closeEntry()
      }
      zip.putNextEntry(ZipEntry("plugins/${appBundle.fileName}"))
      zip.write(Files.readAllBytes(appBundle))
      zip.closeEntry()
    }
    return archive
  }

  private fun bundleJar(bsn: String, version: String): ByteArray {
    val manifest = Manifest().apply {
      mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
      mainAttributes.putValue("Bundle-SymbolicName", bsn)
      mainAttributes.putValue("Bundle-Version", version)
    }
    val bytes = ByteArrayOutputStream()
    JarOutputStream(bytes, manifest).use { }
    return bytes.toByteArray()
  }
}
