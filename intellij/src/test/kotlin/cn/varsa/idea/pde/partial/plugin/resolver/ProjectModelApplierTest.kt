package cn.varsa.idea.pde.partial.plugin.resolver

import cn.varsa.idea.pde.partial.plugin.support.libraryTable
import cn.varsa.idea.pde.partial.plugin.support.updateModel
import cn.varsa.pde.resolver.algo.ResolveOptions
import cn.varsa.pde.resolver.algo.WorkspaceBundleDescriptor
import cn.varsa.pde.resolver.ij.IjModule
import cn.varsa.pde.resolver.ij.IjOrderEntry
import cn.varsa.pde.resolver.ij.IjProjectModel
import cn.varsa.pde.resolver.ij.IjProjectModelBuilder
import cn.varsa.pde.resolver.index.ResolvedBundle
import cn.varsa.pde.resolver.index.TargetPlatformIndex
import cn.varsa.pde.resolver.manifest.BundleManifest
import cn.varsa.pde.resolver.workspace.WorkspaceBundleLoader
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.DependencyScope
import com.intellij.openapi.roots.ExportableOrderEntry
import com.intellij.openapi.roots.JdkOrderEntry
import com.intellij.openapi.roots.LibraryOrderEntry
import com.intellij.openapi.roots.ModuleOrderEntry
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleSourceOrderEntry
import com.intellij.openapi.roots.OrderEntry
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.libraries.Library
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.testFramework.HeavyPlatformTestCase
import org.osgi.framework.Version
import java.nio.file.Files
import java.nio.file.Path
import java.util.NavigableMap
import java.util.TreeMap
import java.util.jar.Attributes
import java.util.jar.JarOutputStream
import java.util.jar.Manifest

/**
 * Applies a project model built by pde's core to modules of a test project the way the module resolvers do, and
 * checks that the modules end up with the model's entries, in its order, as `pde ide-init idea --static-classpath`
 * writes them.
 */
class ProjectModelApplierTest : HeavyPlatformTestCase() {
  private lateinit var root: Path
  private lateinit var pool: Path
  private lateinit var model: IjProjectModel
  private lateinit var host: WorkspaceBundleDescriptor
  private lateinit var tests: WorkspaceBundleDescriptor
  private lateinit var testsModule: Module
  private lateinit var moduleByPath: Map<Path, Module>

  override fun setUp() {
    super.setUp()
    root = Files.createTempDirectory("pde-model-applier").toRealPath()
    VfsRootAccess.allowRootAccess(testRootDisposable, root.toString())
    pool = Files.createDirectories(root.resolve("pool"))
    val targetBundles = listOf(
      targetJar("org.eclipse.osgi", "1.0.0"),
      targetJar("lib.a", "1.0.0"),
      targetJar("lib.a.source", "1.0.0", "Eclipse-SourceBundle" to "lib.a;version=\"1.0.0\""),
      targetDir("lib.dir", "1.0.0", classes = true),
      targetDir("lib.assets", "1.0.0", classes = false),
      targetJar("test.lib", "1.0.0")
    )
    val byBsn: MutableMap<String, NavigableMap<Version, ResolvedBundle>> = hashMapOf()
    targetBundles.forEach { b -> byBsn.computeIfAbsent(b.manifest.bundleSymbolicName!!.key) { TreeMap() }[b.manifest.bundleVersion] = b }

    host = workspace("host", "Bundle-ClassPath: ., lib/own.jar", "Require-Bundle: lib.a, lib.dir, lib.assets")
    Files.writeString(Files.createDirectories(host.path.resolve("lib")).resolve("own.jar"), "")
    tests = workspace("host.tests", "Fragment-Host: host", "Require-Bundle: test.lib")
    model = IjProjectModelBuilder.resolve(TargetPlatformIndex(byBsn), listOf(host, tests), ResolveOptions()).model

    testsModule = createModule("host.tests")
    moduleByPath = mapOf(host.path to module, tests.path to testsModule)
  }

  override fun tearDown() {
    try {
      root.toFile().deleteRecursively()
    } finally {
      super.tearDown()
    }
  }

  private fun manifest(bsn: String, version: String, vararg headers: Pair<String, String>) =
    BundleManifest.parse(mapOf("Bundle-SymbolicName" to bsn, "Bundle-Version" to version, *headers))

  private fun targetJar(bsn: String, version: String, vararg headers: Pair<String, String>): ResolvedBundle {
    val jar = pool.resolve("${bsn}_$version.jar")
    val mf = Manifest().apply {
      mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
      mainAttributes.putValue("Bundle-SymbolicName", bsn)
      mainAttributes.putValue("Bundle-Version", version)
      headers.forEach { (key, value) -> mainAttributes.putValue(key, value) }
    }
    JarOutputStream(Files.newOutputStream(jar), mf).use { }
    return ResolvedBundle(jar, manifest(bsn, version, *headers), false)
  }

  private fun targetDir(bsn: String, version: String, classes: Boolean): ResolvedBundle {
    val dir = Files.createDirectories(pool.resolve("${bsn}_$version"))
    val file = dir.resolve(if (classes) "p/A.class" else "js/app.js")
    Files.createDirectories(file.parent)
    Files.writeString(file, "")
    return ResolvedBundle(dir, manifest(bsn, version), true)
  }

  private fun workspace(bsn: String, vararg headers: String): WorkspaceBundleDescriptor {
    val dir = Files.createDirectories(root.resolve("ws").resolve(bsn))
    Files.createDirectories(dir.resolve("src"))
    Files.createDirectories(dir.resolve("META-INF"))
    Files.writeString(
      dir.resolve("META-INF/MANIFEST.MF"),
      (listOf("Manifest-Version: 1.0", "Bundle-ManifestVersion: 2", "Bundle-SymbolicName: $bsn", "Bundle-Version: 1.0.0") +
        headers).joinToString("\n", postfix = "\n")
    )
    Files.writeString(dir.resolve("build.properties"), "source.. = src/\n")
    return WorkspaceBundleLoader.load(dir)
  }

  /** What a resolve of [area] does: remove the managed entries, apply the model's, order them. */
  private fun resolve(area: Module, ijModule: IjModule) {
    area.updateModel { ProjectModelApplier.removeManagedEntries(it) }
    ProjectModelApplier.apply(area, model, ijModule, moduleByPath) { !ProjectModelApplier.isExtraClasspath(it) }
    ProjectModelApplier.apply(area, model, ijModule, moduleByPath, ProjectModelApplier::isExtraClasspath)
    ProjectModelApplier.arrange(area, ijModule, moduleByPath)
  }

  private fun resolveAll() {
    resolve(module, model.module(host.path)!!)
    resolve(testsModule, model.module(tests.path)!!)
  }

  private fun entries(area: Module): List<OrderEntry> = ModuleRootManager.getInstance(area).orderEntries.toList()

  /** The entries after the JDK and the module's sources, named as in the model. */
  private fun names(area: Module): List<String> = entries(area)
    .filterNot { it is JdkOrderEntry || it is ModuleSourceOrderEntry }
    .map { entry ->
      when (entry) {
        is ModuleOrderEntry -> "module ${entry.moduleName}"
        is LibraryOrderEntry -> entry.libraryName ?: entry.presentableName
        else -> entry.presentableName
      }
    }

  private fun expectedNames(ijModule: IjModule): List<String> = ijModule.orderEntries.map { entry ->
    when (entry) {
      is IjOrderEntry.Module -> "module ${moduleByPath.getValue(entry.bundlePath).name}"
      is IjOrderEntry.ProjectLibrary -> entry.name
      is IjOrderEntry.ModuleLibrary -> entry.library.name
    }
  }

  private fun projectLibraries(name: String): List<Library> = project.libraryTable().libraries.filter { it.name == name }

  fun testModulesGetTheModelEntriesInItsOrder() {
    resolveAll()

    assertEquals(listOf("PDE Runtime", "PDE: lib.a@1.0.0", "PDE: lib.dir@1.0.0"), names(module))
    assertEquals(expectedNames(model.module(host.path)!!), names(module))
    assertEquals(
      listOf("module ${module.name}", "PDE: test.lib@1.0.0", "PDE: lib.a@1.0.0", "PDE: lib.dir@1.0.0"),
      names(testsModule)
    )
    assertEquals(expectedNames(model.module(tests.path)!!), names(testsModule))

    val own = entries(module).filterIsInstance<LibraryOrderEntry>().single { it.libraryName == "PDE Runtime" }
    assertTrue(own.isModuleLevel)
    assertTrue(own.isExported)
    assertEquals(listOf("jar://${host.path.resolve("lib/own.jar")}!/"), own.getRootUrls(OrderRootType.CLASSES).toList())
    entries(testsModule).filterIsInstance<ExportableOrderEntry>().forEach { entry ->
      assertFalse(entry.isExported)
      assertEquals(DependencyScope.COMPILE, entry.scope)
    }

    val libA = projectLibraries("PDE: lib.a@1.0.0").single()
    assertEquals(listOf("jar://${pool.resolve("lib.a_1.0.0.jar")}!/"), libA.getUrls(OrderRootType.CLASSES).toList())
    assertEquals(listOf("jar://${pool.resolve("lib.a.source_1.0.0.jar")}!/"), libA.getUrls(OrderRootType.SOURCES).toList())
    assertEquals(listOf("file://${pool.resolve("lib.dir_1.0.0")}"), projectLibraries("PDE: lib.dir@1.0.0").single().getUrls(OrderRootType.CLASSES).toList())
    assertTrue(projectLibraries("PDE: lib.assets@1.0.0").isEmpty())
  }

  fun testResolvingAgainChangesNothing() {
    resolveAll()
    val first = names(module) to names(testsModule)
    val libraryCount = project.libraryTable().libraries.size

    resolveAll()

    assertEquals(first, names(module) to names(testsModule))
    assertEquals(libraryCount, project.libraryTable().libraries.size)
  }

  fun testEntriesOfAnEarlierResolveAreReplacedAndOthersKept() {
    // What older versions of the plugin left: an exported dependency on the fragment, the bundle root in the
    // Bundle-ClassPath library, a library of a version no longer selected, one without sources.
    val stale = WriteAction.computeAndWait<Map<String, Library>, Throwable> {
      val table = project.libraryTable().modifiableModel
      val libraries = listOf("PDE: lib.a@0.9.0", "PDE: lib.a@1.0.0", "KotlinJavaRuntime", "mine").associateWith { name ->
        table.createLibrary(name).also { library ->
          if (name == "PDE: lib.a@1.0.0") {
            val libraryModel = library.modifiableModel
            libraryModel.addRoot("file://${pool.resolve("lib.a.unpacked")}", OrderRootType.CLASSES)
            libraryModel.commit()
          }
        }
      }
      table.commit()
      libraries.keys.associateWith { project.libraryTable().getLibraryByName(it)!! }
    }
    module.updateModel { model ->
      model.addModuleOrderEntry(testsModule).isExported = true
      model.addLibraryEntry(stale.getValue("mine"))
      model.addLibraryEntry(stale.getValue("PDE: lib.a@0.9.0"))
      model.addLibraryEntry(stale.getValue("KotlinJavaRuntime"))
      model.addLibraryEntry(stale.getValue("PDE: lib.a@1.0.0"))
      WriteAction.run<Throwable> {
        val table = model.moduleLibraryTable.modifiableModel
        val runtime = table.createLibrary("PDE Runtime")
        runtime.modifiableModel.apply { addRoot("file://${host.path}", OrderRootType.CLASSES) }.commit()
        table.commit()
      }
    }

    resolveAll()

    assertEquals(
      listOf("KotlinJavaRuntime", "PDE Runtime", "PDE: lib.a@1.0.0", "PDE: lib.dir@1.0.0", "mine"),
      names(module)
    )
    val own = entries(module).filterIsInstance<LibraryOrderEntry>().single { it.libraryName == "PDE Runtime" }
    assertEquals(listOf("jar://${host.path.resolve("lib/own.jar")}!/"), own.getRootUrls(OrderRootType.CLASSES).toList())
    val libA = projectLibraries("PDE: lib.a@1.0.0").single()
    assertEquals(listOf("jar://${pool.resolve("lib.a_1.0.0.jar")}!/"), libA.getUrls(OrderRootType.CLASSES).toList())
    assertEquals(1, libA.getUrls(OrderRootType.SOURCES).size)
  }
}
