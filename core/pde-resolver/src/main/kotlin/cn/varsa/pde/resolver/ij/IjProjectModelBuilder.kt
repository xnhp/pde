package cn.varsa.pde.resolver.ij

import cn.varsa.pde.resolver.algo.ResolveOptions
import cn.varsa.pde.resolver.algo.ResolveProblem
import cn.varsa.pde.resolver.algo.ResolvedBundle
import cn.varsa.pde.resolver.algo.WorkspaceBundleDescriptor
import cn.varsa.pde.resolver.compile.CompileClasspathEnvironment
import cn.varsa.pde.resolver.compile.CompileClasspathMaterializer
import cn.varsa.pde.resolver.compile.CompileClasspathMaterializerOptions
import cn.varsa.pde.resolver.compile.CompileClasspathResolver
import cn.varsa.pde.resolver.compile.CompileService
import cn.varsa.pde.resolver.index.TargetPlatformIndex
import cn.varsa.pde.resolver.launch.LaunchEnvironment
import cn.varsa.pde.resolver.launch.LaunchPlanner
import cn.varsa.pde.resolver.launch.LaunchResolveSession
import cn.varsa.pde.resolver.launch.LauncherOptions
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import java.util.logging.Logger

/**
 * Builds the [IjProjectModel] from the compile closures `pde compile` resolves ([CompileService.buildSpecs]), so the
 * IntelliJ project and `pde compile` see the same classpath, except that a host doesn't get the dependencies of its
 * own fragments, as in Eclipse PDE. Per workspace bundle with a module, in this order:
 * - its own `Bundle-ClassPath` entries as the exported module library [IjLibraryNames.BUNDLE_CLASSPATH], as Eclipse
 *   PDE's ClasspathComputer exports a bundle's libraries;
 * - its closure in classpath order (a fragment's host first, as Eclipse PDE's addHostPlugin adds it): a workspace
 *   bundle with a module as a module dependency, any other bundle as the project library of its version, with the
 *   target's source bundle of the same version attached. A fragment's closure holds its host's dependencies, so it
 *   gets them without copying the host's entries. Directory roots without class files are left out ([ClassRootFilter]);
 * - its `jars.extra.classpath` entries as the module library [IjLibraryNames.EXTRA_CLASSPATH], not exported, as
 *   Eclipse PDE's RequiredPluginsClasspathContainer.addExtraClasspathEntries adds them to the bundle alone.
 */
object IjProjectModelBuilder {
  private val logger = Logger.getLogger(IjProjectModelBuilder::class.java.name)

  /**
   * @property workspace the workspace bundles, with and without a module.
   * @property closures each workspace bundle's resolved bundles in classpath order, itself included, as in
   *   [CompileService.Output.closures] built without `attachOwnFragments`. Empty gives each module its own entries
   *   only.
   * @property moduleBundles the paths of the workspace bundles that get a module; any other workspace bundle in a
   *   closure becomes a project library.
   * @property target resolves the `platform:` entries of `jars.extra.classpath`; without it the extra classpath is
   *   left out.
   * @property extractionRoot where jars nested in target jars and listed in `jars.extra.classpath` are extracted to;
   *   without it the extra classpath is left out.
   */
  data class Input(
    val workspace: List<WorkspaceBundleDescriptor>,
    val closures: Map<String, List<ResolvedBundle>> = emptyMap(),
    val moduleBundles: Collection<Path> = workspace.map { it.path },
    val target: TargetPlatformIndex? = null,
    val extractionRoot: Path? = null,
    val classRoots: ClassRootFilter = ClassRootFilter()
  )

  /** The model with the resolver's problems per workspace bundle symbolic name. */
  data class Resolved(val model: IjProjectModel, val problems: Map<String, List<ResolveProblem>>)

  /**
   * Resolves the compile closures as `pde compile` does and builds the model from them. [options] are the
   * resolver options for the compile closures, classpath extras included; the launch plan the fragments are
   * attached from is resolved without the extras, as in `pde compile`.
   */
  fun resolve(
    target: TargetPlatformIndex,
    workspace: List<WorkspaceBundleDescriptor>,
    options: ResolveOptions,
    moduleBundles: Collection<Path> = workspace.map { it.path },
    extractionRoot: Path? = null,
    session: LaunchResolveSession? = null
  ): Resolved {
    val environment = LaunchEnvironment(target, workspace, options.copy(classpathExtras = null))
    val plan = LaunchPlanner.build(environment, LauncherOptions(autoStartDefault = false), session)
    val output = CompileService.buildSpecs(plan, workspace, target, options, attachOwnFragments = false)
    val model = build(Input(workspace, output.closures, moduleBundles, target, extractionRoot))
    return Resolved(model, plan.problemsByScope)
  }

  fun build(input: Input): IjProjectModel {
    val modulePaths = input.moduleBundles.map { it.normalized() }.toSet()
    val moduleDescriptors = input.workspace.filter { it.path.normalized() in modulePaths }
    val moduleBsnByPath = moduleDescriptors.mapNotNull { descriptor ->
      descriptor.manifest.bundleSymbolicName?.key?.let { descriptor.path.normalized() to it }
    }.toMap()
    val libraries = linkedMapOf<String, IjLibrary>()

    fun closureEntries(descriptor: WorkspaceBundleDescriptor, bsn: String): List<IjOrderEntry> {
      val self = descriptor.path.normalized()
      val closure = input.closures[bsn]?.takeIf { bundles -> bundles.any { it.isWorkspace && it.path.normalized() == self } }
      if (closure == null) {
        if (input.closures.isNotEmpty()) logger.warning("No resolved compile classpath for $bsn; writing its own entries only")
        return emptyList()
      }
      return closure
        .filterNot { it.isWorkspace && it.path.normalized() == self }
        .mapNotNull { bundle ->
          val path = bundle.path.normalized()
          val moduleBsn = if (bundle.isWorkspace) moduleBsnByPath[path] else null
          if (moduleBsn != null) return@mapNotNull IjOrderEntry.Module(moduleBsn, path)
          // A workspace bundle's output folder may be empty until it is compiled, so only target roots are checked.
          val classes = if (bundle.isWorkspace) bundle.classPathEntries else bundle.classPathEntries.filter(input.classRoots::keep)
          if (classes.isEmpty()) return@mapNotNull null
          val name = IjLibraryNames.projectLibrary(bundle.bsn, bundle.version)
          libraries.getOrPut(name) { IjLibrary(name, classes.distinct(), bundle.sourceEntries.distinct()) }
          IjOrderEntry.ProjectLibrary(name)
        }
        .distinct()
    }

    fun extraClasspathEntries(descriptor: WorkspaceBundleDescriptor, present: List<IjOrderEntry>): List<IjOrderEntry> {
      val target = input.target ?: return emptyList()
      val extractionRoot = input.extractionRoot ?: return emptyList()
      val buildProperties = loadBuildProperties(descriptor.path) ?: return emptyList()
      val workspaceByBsn = input.workspace.mapNotNull { ws -> ws.manifest.bundleSymbolicName?.key?.let { it to ws } }.toMap()
      val resolved = CompileClasspathResolver.resolve(
        CompileClasspathEnvironment(descriptor.path, buildProperties, target, workspaceByBsn)
      )
      if (resolved.entries.isEmpty() && resolved.workspaceDependencies.isEmpty()) return emptyList()
      val materialized = CompileClasspathMaterializer.materialize(resolved, CompileClasspathMaterializerOptions(extractionRoot))
      materialized.problems.forEach { logger.warning("jars.extra.classpath of ${descriptor.path}: ${it.rawEntry}: ${it.message}") }
      val modules = materialized.workspaceDependencies.mapNotNull { bsn ->
        val path = workspaceByBsn[bsn]?.path?.normalized()?.takeIf { it in moduleBsnByPath } ?: return@mapNotNull null
        IjOrderEntry.Module(bsn, path).takeIf { entry -> present.none { it is IjOrderEntry.Module && it.bundlePath == path } }
      }
      val classes = materialized.classpath.map { it.normalized() }.filter { Files.exists(it) }.distinct()
      val library = if (classes.isEmpty()) {
        emptyList()
      } else {
        listOf(IjOrderEntry.ModuleLibrary(IjLibrary(IjLibraryNames.EXTRA_CLASSPATH, classes)))
      }
      return library + modules
    }

    val modules = moduleDescriptors.mapNotNull { descriptor ->
      val bsn = descriptor.manifest.bundleSymbolicName?.key ?: return@mapNotNull null
      val own = bundleClassPath(descriptor).takeIf { it.isNotEmpty() }?.let {
        IjOrderEntry.ModuleLibrary(IjLibrary(IjLibraryNames.BUNDLE_CLASSPATH, it), exported = true)
      }
      val closure = closureEntries(descriptor, bsn)
      val entries = listOfNotNull(own) + closure
      IjModule(bsn, descriptor.path.normalized(), entries + extraClasspathEntries(descriptor, entries))
    }
    if (input.classRoots.dropped > 0) {
      logger.info("Left out ${input.classRoots.dropped} target directory roots without class files.")
    }
    return IjProjectModel(modules, libraries.values.toList())
  }

  /** The bundle's `Bundle-ClassPath` entries that exist, without `.`, which is the module's own output. */
  private fun bundleClassPath(descriptor: WorkspaceBundleDescriptor): List<Path> {
    val root = descriptor.path.normalized()
    if (!Files.isDirectory(root)) return emptyList()
    return descriptor.manifest.bundleClassPath?.keys.orEmpty()
      .map { it.trim() }
      .filter { it.isNotEmpty() && it != "." }
      .map { root.resolve(it).normalize() }
      .filter { it != root && Files.exists(it) }
      .distinct()
  }

  private fun loadBuildProperties(bundleDir: Path): Properties? {
    val file = bundleDir.resolve("build.properties")
    if (!Files.isRegularFile(file)) return null
    return Properties().apply { Files.newInputStream(file).use { load(it) } }
  }

  private fun Path.normalized(): Path = toAbsolutePath().normalize()
}

/**
 * Decides whether a target classpath root goes into the project: a directory only if some `.class` file lies
 * below it, so that unpacked bundles holding only assets (JS, CSS) don't add files for IntelliJ to scan. Jars
 * and paths that aren't directories stay. Each directory is walked once, up to its first class file.
 */
class ClassRootFilter {
  private val hasClasses = mutableMapOf<Path, Boolean>()

  /** The number of distinct directories left out. */
  val dropped: Int get() = hasClasses.values.count { !it }

  fun keep(root: Path): Boolean {
    if (!Files.isDirectory(root)) return true
    return hasClasses.getOrPut(root.toAbsolutePath().normalize()) { containsClassFile(root) }
  }

  private fun containsClassFile(dir: Path): Boolean = try {
    Files.walk(dir).use { paths ->
      paths.anyMatch { it.fileName?.toString()?.endsWith(".class") == true && Files.isRegularFile(it) }
    }
  } catch (ex: Exception) {
    // An unreadable directory stays: leaving out classes is worse than scanning a few files.
    Logger.getLogger(ClassRootFilter::class.java.name).fine("Could not scan $dir for class files: ${ex.message}")
    true
  }
}
