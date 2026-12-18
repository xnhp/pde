package cn.varsa.pde.resolver.cli

import cn.varsa.pde.resolver.cli.LocalP2Repository.Bundle
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `pde runtimes install` with the real p2 installer of `pde target install`, against p2 repositories the test
 * writes itself, so no network is needed. The Gradle build passes the installer jar when it builds the Eclipse
 * runtimes; with `-PskipEclipseRuntimes` (ci.yml) these tests are skipped.
 */
class PdeRuntimeP2InstallTest {
  @Rule @JvmField val tmp = TemporaryFolder()

  private lateinit var installer: PdeRuntime.P2Installer

  private val bundles = listOf(
    Bundle("org.eclipse.osgi", "3.22.0.test"),
    Bundle("org.eclipse.equinox.launcher", "1.6.900.test"),
    Bundle("test.unpacked", "1.0.0", unpacked = true)
  )

  @Before
  fun installerJar() {
    val jar = System.getProperty("pde.test.targetInstaller")?.let { Paths.get(it) }
    assumeTrue("target installer jar not built (-PskipEclipseRuntimes)", jar != null && Files.isRegularFile(jar))
    val cacheDir = System.getProperty("pde.test.targetInstallerCache") ?: tmp.newFolder("installer-cache").toString()
    installer = PdeRuntime.P2Installer.Launcher({ jar }, listOf("--cache=persistent", "--cache-dir=$cacheDir"))
  }

  private fun runtime(pins: List<Bundle> = bundles): PdeRuntime {
    val app = Files.write(tmp.root.toPath().resolve("cn.varsa.pde-1.0.0.jar"), LocalP2Repository.bundleJar("cn.varsa.pde", "1.0.0"))
    return PdeRuntime(tmp.root.toPath().resolve("runtimes"), "1.2.3", pins.map { PinnedBundle(it.poolName) }, app, installer)
  }

  @Test
  fun `installs the pinned bundles from a p2 repository and adds the app bundle`() {
    val repository = LocalP2Repository.write(tmp.newFolder("repo").toPath(), bundles + Bundle("not.pinned", "1.0.0"))
    val runtime = runtime()
    val output = mutableListOf<String>()

    val installed = runtime.installFromRepository(repository.toString()) { output += it }

    assertEquals(runtime.installDir, installed.dir)
    val names = Files.list(installed.plugins).use { s -> s.map { it.fileName.toString() }.sorted().toList() }
    assertEquals(
      listOf("cn.varsa.pde-1.0.0.jar", "org.eclipse.equinox.launcher_1.6.900.test.jar", "org.eclipse.osgi_3.22.0.test.jar", "test.unpacked_1.0.0"),
      names,
      output.joinToString("\n")
    )
    assertTrue(Files.isDirectory(installed.plugins.resolve("test.unpacked_1.0.0")), "p2 unpacks a zipped bundle")
    assertContains(Files.readString(installed.dir.resolve(PdeRuntime.PROPERTIES_FILE)), "repository=${repository.toUri()}")
    // Only the runtime is left in the root: no p2 profile, bundle pool or staging directory.
    assertEquals(listOf("1.2.3"), Files.list(runtime.root).use { s -> s.map { it.fileName.toString() }.toList() })
  }

  @Test
  fun `a pinned bundle missing from the repository fails and names the repository`() {
    val repository = LocalP2Repository.write(tmp.newFolder("repo").toPath(), bundles.take(2))
    val runtime = runtime()
    val output = mutableListOf<String>()

    val error = assertFailsWith<PdeRuntimeInstallException> { runtime.installFromRepository(repository.toString()) { output += it } }

    assertContains(error.message!!, repository.toUri().toString())
    assertContains(error.message!!, "missing")
    assertTrue(output.any { it.contains("test.unpacked") }, output.joinToString("\n"))
    assertNull(runtime.installed())
    assertEquals(emptyList(), runtime.installedVersions())
  }

  @Test
  fun `an unreachable repository fails and names it`() {
    val port = ServerSocket(0).use { it.localPort }
    val repository = "http://127.0.0.1:$port/releases/2024-12"
    val runtime = runtime()

    val error = assertFailsWith<PdeRuntimeInstallException> { runtime.installFromRepository(repository) }

    assertContains(error.message!!, repository)
    assertContains(error.message!!, "could not be loaded")
    assertNull(runtime.installed())
  }

  @Test
  fun `a missing local repository fails and names it`() {
    val repository: Path = tmp.root.toPath().resolve("no-such-repo")
    val error = assertFailsWith<PdeRuntimeInstallException> { runtime().installFromRepository(repository.toString()) }
    assertContains(error.message!!, repository.toUri().toString())
  }
}
