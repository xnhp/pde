package cn.varsa.idea.pde.partial.plugin.resolver

import cn.varsa.idea.pde.partial.plugin.cache.*
import cn.varsa.idea.pde.partial.plugin.facet.*
import cn.varsa.idea.pde.partial.plugin.i18n.EclipsePDEPartialBundles.message
import cn.varsa.idea.pde.partial.plugin.openapi.resolver.*
import com.intellij.openapi.module.*

/**
 * Applies the module's `jars.extra.classpath` library of the project model ([projectModel]): the module's own
 * entries and the `platform:` entries of `build.properties`, compile scope, not exported, as Eclipse PDE adds them
 * to the bundle alone. Nested jars of target jars are extracted below the project's `out/tmp_lib`.
 */
class PdeModuleCompileOnlyResolver : BuildLibraryResolver {
  override val displayName: String = message("resolver.pde.buildCompileOnly")

  override fun resolve(area: Module) {
    PDEFacet.getInstance(area) ?: return

    val ctx = buildResolverContext(area.project, BundleManifestCacheService.getInstance(area.project))
    val entry = ctx.workspaceEntry(area) ?: return
    val resolved = ctx.projectModel()
    val module = resolved.model.module(entry.path) ?: return
    ProjectModelApplier.apply(area, resolved.model, module, ctx.moduleByPath, ProjectModelApplier::isExtraClasspath)
  }

  override fun postResolve(area: Module) {
    PDEFacet.getInstance(area) ?: return
    arrangeModule(area)
  }
}
