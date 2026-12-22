package cn.varsa.idea.pde.partial.plugin.resolver

import cn.varsa.idea.pde.partial.common.KotlinOrderEntryName
import cn.varsa.idea.pde.partial.plugin.config.ProjectLibraryIndexService
import cn.varsa.idea.pde.partial.plugin.support.applicationInvokeAndWait
import cn.varsa.idea.pde.partial.plugin.support.libraryTable
import cn.varsa.idea.pde.partial.plugin.support.updateModel
import cn.varsa.idea.pde.partial.plugin.support.writeCompute
import cn.varsa.idea.pde.partial.plugin.support.writeRun
import cn.varsa.pde.resolver.ij.IjLibrary
import cn.varsa.pde.resolver.ij.IjLibraryNames
import cn.varsa.pde.resolver.ij.IjModule
import cn.varsa.pde.resolver.ij.IjOrderEntry
import cn.varsa.pde.resolver.ij.IjProjectModel
import cn.varsa.pde.resolver.ij.IjScope
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.DependencyScope
import com.intellij.openapi.roots.ExportableOrderEntry
import com.intellij.openapi.roots.JdkOrderEntry
import com.intellij.openapi.roots.LibraryOrderEntry
import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.openapi.roots.ModuleOrderEntry
import com.intellij.openapi.roots.ModuleSourceOrderEntry
import com.intellij.openapi.roots.OrderEntry
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.libraries.Library
import com.intellij.openapi.vfs.JarFileSystem
import com.intellij.openapi.vfs.LocalFileSystem
import java.nio.file.Path

/**
 * Applies a module of the [IjProjectModel] to an IntelliJ module, as `pde ide-init idea --static-classpath` writes
 * it to the module file. Entries pde doesn't manage (the JDK, the module's sources, Kotlin's runtime, libraries
 * a user added) stay.
 */
internal object ProjectModelApplier {

  /** The `jars.extra.classpath` library, which [PdeModuleCompileOnlyResolver] applies. */
  fun isExtraClasspath(entry: IjOrderEntry): Boolean =
    entry is IjOrderEntry.ModuleLibrary && entry.library.name == IjLibraryNames.EXTRA_CLASSPATH

  /**
   * Removes the entries a resolve sets: every module dependency, and every library entry named as pde names its
   * libraries, so that a module resolved before, by this or an older version of the plugin or written by
   * `pde ide-init idea`, gets the model's entries once. The project libraries themselves stay for reuse.
   */
  fun removeManagedEntries(model: ModifiableRootModel) {
    val modules = mutableListOf<Module>()
    val libraries = mutableListOf<Library>()
    model.orderEntries.forEach { entry ->
      when (entry) {
        is ModuleOrderEntry -> entry.module?.let { modules += it }
        is LibraryOrderEntry -> entry.library?.takeIf { IjLibraryNames.isManaged(it.name) }?.let { libraries += it }
      }
    }
    // Re-find each entry in this model to avoid bridge mismatches.
    modules.forEach { module -> model.findModuleOrderEntry(module)?.let { model.removeOrderEntry(it) } }
    libraries.forEach { library -> model.findLibraryOrderEntry(library)?.let { model.removeOrderEntry(it) } }
  }

  /**
   * Adds the entries of [module] that [include] selects to [area], creating or updating the project libraries
   * they refer to. Entries already present get the model's scope and export flag.
   */
  fun apply(
    area: Module,
    projectModel: IjProjectModel,
    module: IjModule,
    moduleByPath: Map<Path, Module>,
    include: (IjOrderEntry) -> Boolean
  ) {
    val entries = module.orderEntries.filter(include)
    if (entries.isEmpty()) return
    val projectLibraries = ensureProjectLibraries(
      area.project, entries.filterIsInstance<IjOrderEntry.ProjectLibrary>().mapNotNull { projectModel.library(it.name) }
    )
    val moduleLibraryRoots = entries.filterIsInstance<IjOrderEntry.ModuleLibrary>()
      .associate { it.library.name to rootUrls(it.library.classes) }

    area.updateModel { model ->
      entries.forEach { entry ->
        when (entry) {
          is IjOrderEntry.Module -> {
            val dependency = moduleByPath[entry.bundlePath]?.takeIf { it != area } ?: return@forEach
            val orderEntry = model.findModuleOrderEntry(dependency) ?: model.addModuleOrderEntry(dependency)
            orderEntry.configure(entry)
          }
          is IjOrderEntry.ProjectLibrary -> {
            val library = projectLibraries[entry.name] ?: return@forEach
            val orderEntry = model.findLibraryOrderEntry(library) ?: model.addLibraryEntry(library)
            orderEntry.configure(entry)
          }
          is IjOrderEntry.ModuleLibrary ->
            applyModuleLibrary(model, entry, moduleLibraryRoots[entry.library.name].orEmpty())
        }
      }
    }
  }

  /** Orders [area]'s entries as [arrangeOrderEntries] does, with [module]'s entries in the model's order. */
  fun arrange(area: Module, module: IjModule, moduleByPath: Map<Path, Module>) {
    val managedOrder = module.orderEntries.mapNotNull { entry ->
      when (entry) {
        is IjOrderEntry.Module -> moduleByPath[entry.bundlePath]?.name?.let(::moduleKey)
        is IjOrderEntry.ProjectLibrary -> libraryKey(entry.name)
        is IjOrderEntry.ModuleLibrary -> libraryKey(entry.library.name)
      }
    }
    area.updateModel { model ->
      val current = model.orderEntries.toList()
      val arranged = arrangeOrderEntries(
        current,
        managedOrder,
        keyOf = { entry ->
          when (entry) {
            is ModuleOrderEntry -> moduleKey(entry.moduleName)
            is LibraryOrderEntry -> entry.libraryName?.let(::libraryKey)
            else -> null
          }
        },
        isLeading = { it is JdkOrderEntry || it is ModuleSourceOrderEntry },
        isKotlin = { it.presentableName.startsWith(KotlinOrderEntryName) }
      )
      if (arranged != current) model.rearrangeOrderEntries(arranged.toTypedArray<OrderEntry>())
    }
  }

  private fun applyModuleLibrary(model: ModifiableRootModel, entry: IjOrderEntry.ModuleLibrary, roots: List<String>) {
    val name = entry.library.name
    applicationInvokeAndWait {
      val tableModel = model.moduleLibraryTable.modifiableModel
      val library = tableModel.getLibraryByName(name) ?: writeCompute { tableModel.createLibrary(name) }
      val libraryModel = library.modifiableModel
      libraryModel.getUrls(OrderRootType.CLASSES).forEach { libraryModel.removeRoot(it, OrderRootType.CLASSES) }
      roots.forEach { libraryModel.addRoot(it, OrderRootType.CLASSES) }
      writeRun {
        libraryModel.commit()
        tableModel.commit()
      }
    }
    model.orderEntries.filterIsInstance<LibraryOrderEntry>()
      .firstOrNull { it.isModuleLevel && it.libraryName == name }
      ?.configure(entry)
  }

  /** Creates the project libraries that are missing and updates the roots of those that differ. */
  private fun ensureProjectLibraries(project: Project, libraries: List<IjLibrary>): Map<String, Library> {
    if (libraries.isEmpty()) return emptyMap()
    val roots = libraries.distinctBy { it.name }.associate { it.name to (rootUrls(it.classes) to rootUrls(it.sources)) }
    applicationInvokeAndWait {
      writeRun {
        val tableModel = project.libraryTable().modifiableModel
        roots.forEach { (name, urls) ->
          val (classes, sources) = urls
          val library = tableModel.getLibraryByName(name) ?: tableModel.createLibrary(name)
          if (library.getUrls(OrderRootType.CLASSES).toList() != classes ||
            library.getUrls(OrderRootType.SOURCES).toList() != sources
          ) {
            val libraryModel = library.modifiableModel
            listOf(OrderRootType.CLASSES to classes, OrderRootType.SOURCES to sources).forEach { (type, wanted) ->
              libraryModel.getUrls(type).forEach { libraryModel.removeRoot(it, type) }
              wanted.forEach { libraryModel.addRoot(it, type) }
            }
            libraryModel.commit()
          }
        }
        tableModel.commit()
      }
    }
    ProjectLibraryIndexService.getInstance(project).rebuild(project)
    val table = project.libraryTable()
    return roots.keys.mapNotNull { name -> table.getLibraryByName(name)?.let { name to it } }.toMap()
  }

  /** The URLs of [paths] that exist: a directory as itself, a jar as its root. */
  private fun rootUrls(paths: List<Path>): List<String> {
    val local = LocalFileSystem.getInstance()
    val jars = JarFileSystem.getInstance()
    return paths.mapNotNull { path ->
      val file = local.findFileByNioFile(path) ?: local.refreshAndFindFileByNioFile(path) ?: return@mapNotNull null
      if (file.isDirectory) file.url else jars.getJarRootForLocalFile(file)?.url
    }.distinct()
  }

  private fun ExportableOrderEntry.configure(entry: IjOrderEntry) {
    scope = entry.scope.toDependencyScope()
    isExported = entry.exported
  }

  private fun IjScope.toDependencyScope(): DependencyScope = when (this) {
    IjScope.COMPILE -> DependencyScope.COMPILE
    IjScope.TEST -> DependencyScope.TEST
    IjScope.RUNTIME -> DependencyScope.RUNTIME
    IjScope.PROVIDED -> DependencyScope.PROVIDED
  }
}
