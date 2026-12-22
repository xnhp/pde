package cn.varsa.pde.resolver.ij

import java.nio.file.Path

/**
 * The IntelliJ project for a set of workspace bundles, without any IntelliJ dependency: one module per workspace
 * bundle with its order entries, and the project libraries those entries refer to. `pde ide-init idea` writes it as
 * `.idea` XML, pde's IntelliJ plugin applies it through IntelliJ's API, so both produce the same dependencies.
 *
 * Built by [IjProjectModelBuilder].
 */
data class IjProjectModel(
  val modules: List<IjModule>,
  /** The project libraries the modules refer to, each once, in the order they are first referred to. */
  val libraries: List<IjLibrary>
) {
  private val modulesByPath = modules.associateBy { it.bundlePath }
  private val librariesByName = libraries.associateBy { it.name }

  fun module(bundlePath: Path): IjModule? = modulesByPath[bundlePath.toAbsolutePath().normalize()]

  fun library(name: String): IjLibrary? = librariesByName[name]
}

/**
 * The module of a workspace bundle.
 *
 * @property bundlePath the bundle directory, absolute and normalized; identifies the module.
 * @property orderEntries the entries after the JDK and the module's own sources, in classpath order.
 */
data class IjModule(
  val bsn: String,
  val bundlePath: Path,
  val orderEntries: List<IjOrderEntry>
)

/** A library: its class roots (jars or directories) and source roots. */
data class IjLibrary(
  val name: String,
  val classes: List<Path>,
  val sources: List<Path> = emptyList()
)

/** IntelliJ's dependency scopes. pde writes only [COMPILE] so far. */
enum class IjScope { COMPILE, TEST, RUNTIME, PROVIDED }

sealed interface IjOrderEntry {
  val scope: IjScope
  val exported: Boolean

  /** A dependency on the module of another workspace bundle. */
  data class Module(
    val bsn: String,
    val bundlePath: Path,
    override val scope: IjScope = IjScope.COMPILE,
    override val exported: Boolean = false
  ) : IjOrderEntry

  /** A reference to the project library [name] in [IjProjectModel.libraries]. */
  data class ProjectLibrary(
    val name: String,
    override val scope: IjScope = IjScope.COMPILE,
    override val exported: Boolean = false
  ) : IjOrderEntry

  /** A library only this module has. */
  data class ModuleLibrary(
    val library: IjLibrary,
    override val scope: IjScope = IjScope.COMPILE,
    override val exported: Boolean = false
  ) : IjOrderEntry
}

/**
 * The names pde gives the libraries it manages. pde's IntelliJ plugin has used them since before the model, and
 * recognizes its entries by them, so a project it resolved before is updated in place.
 */
object IjLibraryNames {
  /** The module library holding the bundle's own `Bundle-ClassPath` entries. */
  const val BUNDLE_CLASSPATH = "PDE Runtime"

  /** The module library holding the bundle's `jars.extra.classpath` entries. */
  const val EXTRA_CLASSPATH = "PDE CompileOnly"

  /** The prefix of the project library of each bundle version. */
  const val PROJECT_LIBRARY_PREFIX = "PDE: "

  /** The separator between symbolic name and version in a project library's name. */
  const val VERSION_SEPARATOR = "@"

  fun projectLibrary(bsn: String, version: Any): String = "$PROJECT_LIBRARY_PREFIX$bsn$VERSION_SEPARATOR$version"

  /** Whether [name] is one of the library names pde manages. */
  fun isManaged(name: String?): Boolean =
    name != null && (name == BUNDLE_CLASSPATH || name == EXTRA_CLASSPATH || name.startsWith(PROJECT_LIBRARY_PREFIX))
}
