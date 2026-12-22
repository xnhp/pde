package cn.varsa.idea.pde.partial.plugin.resolver

import cn.varsa.idea.pde.partial.plugin.cache.*
import cn.varsa.idea.pde.partial.plugin.facet.*
import cn.varsa.idea.pde.partial.plugin.i18n.EclipsePDEPartialBundles.message
import cn.varsa.idea.pde.partial.plugin.openapi.resolver.*
import cn.varsa.idea.pde.partial.plugin.support.*
import com.intellij.openapi.module.*

/**
 * Applies the module's part of the project model ([projectModel]): its `Bundle-ClassPath` library, its module
 * dependencies and the project libraries of its closure, a fragment's host first. The `jars.extra.classpath`
 * library is [PdeModuleCompileOnlyResolver]'s.
 */
class PdeModuleRuntimeLibraryResolver : ManifestLibraryResolver {
  override val displayName: String = message("resolver.pde.moduleRuntime")

  override fun preResolve(area: Module) {
    PDEFacet.getInstance(area) ?: return
    area.updateModel { model -> ProjectModelApplier.removeManagedEntries(model) }
  }

  override fun resolve(area: Module) {
    PDEFacet.getInstance(area) ?: return

    val project = area.project
    val cacheService = BundleManifestCacheService.getInstance(project)
    cacheService.getManifest(area) ?: return

    val ctx = buildResolverContext(project, cacheService)
    val entry = ctx.workspaceEntry(area) ?: return
    val resolved = ctx.projectModel()
    entry.manifest.bundleSymbolicName?.key?.let { bsn ->
      notifyResolverProblems(project, area.name, resolved.problems[bsn].orEmpty())
    }
    val module = resolved.model.module(entry.path) ?: return
    ProjectModelApplier.apply(area, resolved.model, module, ctx.moduleByPath) { !ProjectModelApplier.isExtraClasspath(it) }
  }

  override fun postResolve(area: Module) {
    PDEFacet.getInstance(area) ?: return
    arrangeModule(area)
  }
}

/** Orders [area]'s entries after the project model, if the module is in it. */
internal fun arrangeModule(area: Module) {
  val project = area.project
  val ctx = buildResolverContext(project, BundleManifestCacheService.getInstance(project))
  val entry = ctx.workspaceEntry(area) ?: return
  val module = ctx.projectModel().model.module(entry.path) ?: return
  ProjectModelApplier.arrange(area, module, ctx.moduleByPath)
}
