package cn.varsa.idea.pde.partial.plugin.resolver

import cn.varsa.idea.pde.partial.plugin.cache.BundleManifestCacheService
import cn.varsa.idea.pde.partial.plugin.config.PdeFeatureFlags
import cn.varsa.idea.pde.partial.plugin.config.PreferenceService
import cn.varsa.idea.pde.partial.plugin.config.PluginTargetIndexService
import cn.varsa.idea.pde.partial.plugin.config.ResolveSessionService
import cn.varsa.idea.pde.partial.plugin.support.allPDEModules
import cn.varsa.pde.resolver.algo.ClasspathExtras
import cn.varsa.pde.resolver.algo.ResolveOptions
import cn.varsa.pde.resolver.algo.WorkspaceBundleDescriptor
import cn.varsa.pde.resolver.ij.IjProjectModelBuilder
import cn.varsa.pde.resolver.workspace.WorkspaceBundleLoader
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.vfs.VirtualFile
import java.nio.file.Path
import java.nio.file.Paths

internal data class ResolverContext(
  val project: Project,
  val cache: BundleManifestCacheService,
  val tpService: PluginTargetIndexService,
  val moduleByBsn: Map<String, Module>,
  val workspace: List<WorkspaceBundleDescriptor>,
  val descriptorByModule: MutableMap<Module, WorkspaceBundleDescriptor>,
  val targetIndex: cn.varsa.pde.resolver.index.TargetPlatformIndex
)

internal fun buildResolverContext(
  project: Project,
  cache: BundleManifestCacheService
): ResolverContext {
  val tpService = PluginTargetIndexService.getInstance(project)
  val allPdeModules = project.allPDEModules()
  val moduleByBsn = allPdeModules.mapNotNull { module ->
    val manifest = cache.getManifest(module)
    val bsn = manifest?.bundleSymbolicName?.key
    if (bsn != null) bsn to module else null
  }.toMap()

  fun modulePath(module: Module): java.nio.file.Path? {
    val root: VirtualFile = ModuleRootManager.getInstance(module).contentRoots.firstOrNull() ?: return null
    return Paths.get(root.path)
  }

  val descriptorByModule = mutableMapOf<Module, WorkspaceBundleDescriptor>()
  val workspace = allPdeModules.mapNotNull { module ->
    val path = modulePath(module) ?: return@mapNotNull null
    val descriptor = runCatching { WorkspaceBundleLoader.load(path) }
      .getOrElse { cache.getManifest(module)?.let { WorkspaceBundleDescriptor(path, it) } }
    descriptor?.also { descriptorByModule[module] = it }
  }
  val targetIndex = tpService.getIndex()

  return ResolverContext(project, cache, tpService, moduleByBsn, workspace, descriptorByModule, targetIndex)
}

internal fun ResolverContext.workspaceEntry(module: Module): WorkspaceBundleDescriptor? {
  descriptorByModule[module]?.let { return it }
  val root = ModuleRootManager.getInstance(module).contentRoots.firstOrNull() ?: return null
  val path = Paths.get(root.path)
  val descriptor = runCatching { WorkspaceBundleLoader.load(path) }
    .getOrElse { cache.getManifest(module)?.let { WorkspaceBundleDescriptor(path, it) } }
  descriptor?.let { descriptorByModule[module] = it }
  return descriptor
}

internal fun ResolverContext.options(includeHosts: Boolean): ResolveOptions = ResolveOptions(
  whitelistPrefixes = if (PdeFeatureFlags.bundleWhitelist) {
    PreferenceService.getInstance(project).libraryWhitelist
  } else {
    emptySet()
  },
  preferWorkspace = true,
  includeHostsForFragments = includeHosts
)

/** The modules by their bundle directory, absolute and normalized, as the project model identifies them. */
internal val ResolverContext.moduleByPath: Map<Path, Module>
  get() = descriptorByModule.entries.associate { (module, descriptor) -> descriptor.path.toAbsolutePath().normalize() to module }

/**
 * The project model of the current resolve session, built once from all PDE modules: the compile closures
 * `pde compile` resolves, with the classpath entries Eclipse PDE adds beyond the manifest (`additional.bundles`,
 * the JUnit 5 runtime). The target definition's implicit dependencies aren't known here, so they are left out.
 */
internal fun ResolverContext.projectModel(): IjProjectModelBuilder.Resolved {
  val session = ResolveSessionService.getInstance(project)
  return session.projectModel {
    val options = options(includeHosts = true).copy(classpathExtras = ClasspathExtras())
    val extractionRoot = project.presentableUrl?.let { Paths.get(it, "out", "tmp_lib") }
    // The resolver needs a symbolic name; a module without one gets no entries.
    val bundles = workspace.filter { it.manifest.bundleSymbolicName != null }
    IjProjectModelBuilder.resolve(
      targetIndex, bundles, options,
      moduleBundles = bundles.map { it.path },
      extractionRoot = extractionRoot,
      session = session.asLaunchSession()
    )
  }
}
