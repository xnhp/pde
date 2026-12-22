package cn.varsa.pde.resolver.ij

import cn.varsa.pde.resolver.algo.ClasspathExtras
import cn.varsa.pde.resolver.algo.ResolveOptions
import cn.varsa.pde.resolver.algo.WorkspaceBundleDescriptor
import cn.varsa.pde.resolver.compile.CompileService
import cn.varsa.pde.resolver.index.ResolvedBundle
import cn.varsa.pde.resolver.index.TargetPlatformIndex
import cn.varsa.pde.resolver.launch.LaunchEnvironment
import cn.varsa.pde.resolver.launch.LaunchPlanner
import cn.varsa.pde.resolver.launch.LauncherOptions
import cn.varsa.pde.resolver.manifest.BundleManifest
import cn.varsa.pde.resolver.workspace.WorkspaceBundleLoader
import org.junit.After
import org.junit.Test
import org.osgi.framework.Version
import java.nio.file.Files
import java.nio.file.Path
import java.util.NavigableMap
import java.util.TreeMap
import java.util.jar.Attributes
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IjProjectModelBuilderTest {
  private val root: Path = Files.createTempDirectory("ij-model").toRealPath()
  private val pool: Path = Files.createDirectories(root.resolve("pool"))
  private val targetBundles = mutableListOf<ResolvedBundle>()

  @After
  fun cleanUp() {
    root.toFile().deleteRecursively()
  }

  private fun manifest(bsn: String, version: String, vararg headers: Pair<String, String>) =
    BundleManifest.parse(mapOf("Bundle-SymbolicName" to bsn, "Bundle-Version" to version, *headers))

  /** A directory bundle in the target, with a class file unless [classes] is false. */
  private fun targetDir(bsn: String, version: String, vararg headers: Pair<String, String>, classes: Boolean = true): Path {
    val dir = Files.createDirectories(pool.resolve("${bsn}_$version"))
    if (classes) Files.writeString(Files.createDirectories(dir.resolve("p")).resolve("A.class"), "")
    else Files.writeString(Files.createDirectories(dir.resolve("js")).resolve("app.js"), "")
    targetBundles += ResolvedBundle(dir, manifest(bsn, version, *headers), true)
    return dir
  }

  /** A jar bundle in the target, holding [entries] as empty files. */
  private fun targetJar(bsn: String, version: String, vararg headers: Pair<String, String>, entries: List<String> = emptyList()): Path {
    val jar = pool.resolve("${bsn}_$version.jar")
    val mf = Manifest().apply {
      mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
      mainAttributes.putValue("Bundle-SymbolicName", bsn)
      mainAttributes.putValue("Bundle-Version", version)
      headers.forEach { (key, value) -> mainAttributes.putValue(key, value) }
    }
    JarOutputStream(Files.newOutputStream(jar), mf).use { out ->
      entries.forEach { out.putNextEntry(JarEntry(it)); out.closeEntry() }
    }
    targetBundles += ResolvedBundle(jar, manifest(bsn, version, *headers), false)
    return jar
  }

  private fun target(): TargetPlatformIndex {
    val byBsn: MutableMap<String, NavigableMap<Version, ResolvedBundle>> = hashMapOf()
    targetBundles.forEach { b -> byBsn.computeIfAbsent(b.manifest.bundleSymbolicName!!.key) { TreeMap() }[b.manifest.bundleVersion] = b }
    return TargetPlatformIndex(byBsn)
  }

  /** A workspace bundle directory with a source folder, loaded as `pde` loads it. */
  private fun workspace(bsn: String, vararg headers: String, buildProperties: String = "source.. = src/\n"): WorkspaceBundleDescriptor {
    val dir = Files.createDirectories(root.resolve("ws").resolve(bsn))
    Files.createDirectories(dir.resolve("src"))
    Files.createDirectories(dir.resolve("META-INF"))
    Files.writeString(
      dir.resolve("META-INF/MANIFEST.MF"),
      (listOf("Manifest-Version: 1.0", "Bundle-ManifestVersion: 2", "Bundle-SymbolicName: $bsn", "Bundle-Version: 1.0.0") +
        headers).joinToString("\n", postfix = "\n")
    )
    Files.writeString(dir.resolve("build.properties"), buildProperties)
    return WorkspaceBundleLoader.load(dir)
  }

  private fun IjProjectModel.module(bsn: String): IjModule = modules.single { it.bsn == bsn }

  private fun IjModule.names(): List<String> = orderEntries.map { entry ->
    when (entry) {
      is IjOrderEntry.Module -> "module ${entry.bsn}"
      is IjOrderEntry.ProjectLibrary -> entry.name
      is IjOrderEntry.ModuleLibrary -> entry.library.name
    }
  }

  @Test
  fun `module lists its own jars, then its closure in classpath order, as project libraries named by version`() {
    targetJar("org.eclipse.osgi", "1.0.0")
    targetJar("lib.a", "1.0.0", "Export-Package" to "lib.a")
    targetJar("lib.a.source", "1.0.0", "Eclipse-SourceBundle" to "lib.a;version=\"1.0.0\"")
    targetDir("lib.b", "2.0.0", "Export-Package" to "lib.b")
    val app = workspace("app", "Bundle-ClassPath: ., lib/own.jar", "Require-Bundle: lib.a, lib.b, dep")
    Files.createDirectories(app.path.resolve("lib"))
    Files.writeString(app.path.resolve("lib/own.jar"), "")
    val dep = workspace("dep", "Require-Bundle: lib.b")
    val workspace = listOf(app, dep)

    val model = IjProjectModelBuilder.resolve(target(), workspace, ResolveOptions()).model

    val module = model.module("app")
    assertEquals(listOf("PDE Runtime", "PDE: lib.a@1.0.0", "PDE: lib.b@2.0.0", "module dep"), module.names())
    val own = module.orderEntries.first() as IjOrderEntry.ModuleLibrary
    assertTrue(own.exported)
    assertEquals(listOf(app.path.resolve("lib/own.jar")), own.library.classes)
    // Dependencies aren't exported: each module's closure is complete.
    assertTrue(module.orderEntries.drop(1).none { it.exported })
    assertTrue(module.orderEntries.all { it.scope == IjScope.COMPILE })

    val libA = model.library("PDE: lib.a@1.0.0")!!
    assertEquals(listOf(pool.resolve("lib.a_1.0.0.jar")), libA.classes)
    assertEquals(listOf(pool.resolve("lib.a.source_1.0.0.jar")), libA.sources)
    // A library both modules use is listed once.
    assertEquals(listOf("PDE: lib.b@2.0.0"), model.module("dep").names())
    assertEquals(1, model.libraries.count { it.name == "PDE: lib.b@2.0.0" })
  }

  @Test
  fun `fragment depends on its host first and gets the host's dependencies, the host not its fragment`() {
    targetJar("org.eclipse.osgi", "1.0.0")
    targetJar("lib.a", "1.0.0")
    targetJar("test.lib", "1.0.0")
    val host = workspace("host", "Require-Bundle: lib.a")
    val tests = workspace("host.tests", "Fragment-Host: host", "Require-Bundle: test.lib")

    val model = IjProjectModelBuilder.resolve(target(), listOf(host, tests), ResolveOptions()).model

    assertEquals(listOf("module host", "PDE: test.lib@1.0.0", "PDE: lib.a@1.0.0"), model.module("host.tests").names())
    assertEquals(listOf("PDE: lib.a@1.0.0"), model.module("host").names())
  }

  @Test
  fun `target directory roots without class files are left out, and a bundle left without roots too`() {
    targetJar("org.eclipse.osgi", "1.0.0")
    val dir = targetDir("lib.dir", "1.0.0", "Bundle-ClassPath" to "., web/")
    Files.writeString(Files.createDirectories(dir.resolve("web")).resolve("style.css"), "")
    targetDir("lib.assets", "1.0.0", classes = false)
    val app = workspace("app", "Require-Bundle: lib.dir, lib.assets")

    val filter = ClassRootFilter()
    val plan = LaunchPlanner.build(LaunchEnvironment(target(), listOf(app)), LauncherOptions())
    val output = CompileService.buildSpecs(plan, listOf(app), target(), ResolveOptions())
    val model = IjProjectModelBuilder.build(IjProjectModelBuilder.Input(listOf(app), output.closures, classRoots = filter))

    assertEquals(listOf("PDE: lib.dir@1.0.0"), model.module("app").names())
    assertEquals(listOf(dir), model.library("PDE: lib.dir@1.0.0")!!.classes)
    assertNull(model.library("PDE: lib.assets@1.0.0"))
    assertEquals(2, filter.dropped)
  }

  @Test
  fun `workspace bundle without a module becomes a project library`() {
    targetJar("org.eclipse.osgi", "1.0.0")
    val app = workspace("app", "Require-Bundle: plain")
    val plain = workspace("plain")

    val model = IjProjectModelBuilder.resolve(target(), listOf(app, plain), ResolveOptions(), moduleBundles = listOf(app.path)).model

    assertEquals(listOf("app"), model.modules.map { it.bsn })
    assertEquals(listOf("PDE: plain@1.0.0"), model.module("app").names())
    assertEquals(plain.classPathEntries, model.library("PDE: plain@1.0.0")!!.classes)
  }

  @Test
  fun `jars extra classpath becomes a module library of the bundle alone, after its closure`() {
    targetJar("org.eclipse.osgi", "1.0.0")
    targetJar("lib.nested", "1.0.0", entries = listOf("lib/inner.jar"))
    val other = workspace("other")
    val app = workspace(
      "app",
      buildProperties = "source.. = src/\njars.extra.classpath = local/extra.jar,platform:/plugin/lib.nested/lib/inner.jar,platform:/plugin/other\n"
    )
    Files.createDirectories(app.path.resolve("local"))
    Files.writeString(app.path.resolve("local/extra.jar"), "")
    val extraction = root.resolve("out/tmp_lib")

    val model = IjProjectModelBuilder.resolve(target(), listOf(app, other), ResolveOptions(), extractionRoot = extraction).model

    val module = model.module("app")
    assertEquals(listOf("PDE CompileOnly", "module other"), module.names())
    val extra = module.orderEntries.first() as IjOrderEntry.ModuleLibrary
    assertTrue(!extra.exported)
    assertEquals(listOf(app.path.resolve("local/extra.jar"), extraction.resolve("lib.nested_lib_inner.jar")), extra.library.classes)
  }

  @Test
  fun `classpath extras join the closure`() {
    targetJar("org.eclipse.osgi", "1.0.0")
    targetJar("extra.lib", "1.0.0")
    val app = workspace("app", buildProperties = "source.. = src/\nadditional.bundles = extra.lib\n")

    val model = IjProjectModelBuilder.resolve(
      target(), listOf(app), ResolveOptions(classpathExtras = ClasspathExtras())
    ).model

    assertEquals(listOf("PDE: extra.lib@1.0.0"), model.module("app").names())
  }

  @Test
  fun `without closures a module holds only its own entries`() {
    val app = workspace("app", "Bundle-ClassPath: lib/a.jar, lib/missing.jar")
    Files.createDirectories(app.path.resolve("lib"))
    Files.writeString(app.path.resolve("lib/a.jar"), "")

    val model = IjProjectModelBuilder.build(IjProjectModelBuilder.Input(listOf(app)))

    assertEquals(listOf("PDE Runtime"), model.module("app").names())
    assertEquals(emptyList(), model.libraries)
  }
}
