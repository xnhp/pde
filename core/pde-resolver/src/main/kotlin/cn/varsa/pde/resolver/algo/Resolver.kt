package cn.varsa.pde.resolver.algo

import cn.varsa.pde.resolver.index.TargetPlatformIndex
import cn.varsa.pde.resolver.index.ResolvedBundle as TargetResolvedBundle
import cn.varsa.pde.resolver.manifest.BundleManifest
import cn.varsa.pde.resolver.manifest.CapabilityClause
import cn.varsa.pde.resolver.manifest.exportedPackageVersions
import cn.varsa.pde.resolver.manifest.fragmentHostAndVersionRange
import cn.varsa.pde.resolver.manifest.importedPackageAndVersion
import cn.varsa.pde.resolver.manifest.provideCapabilityClauses
import cn.varsa.pde.resolver.manifest.requireCapabilityClauses
import cn.varsa.pde.resolver.manifest.requiredBundleAndVersion
import cn.varsa.pde.resolver.manifest.reexportRequiredBundleAndVersion
import org.osgi.framework.Constants.FILTER_DIRECTIVE
import org.osgi.framework.Constants.SYSTEM_BUNDLE_SYMBOLICNAME
import org.osgi.framework.Filter
import org.osgi.framework.FrameworkUtil
import org.osgi.framework.Version
import org.osgi.framework.VersionRange
import java.lang.module.ModuleFinder
import java.nio.file.Files
import java.nio.file.Path

/** Description of a workspace bundle (typically an IDE module). */
data class WorkspaceBundleDescriptor(
  val path: Path,
  val manifest: BundleManifest,
  val classPathEntries: List<Path> = listOf(path.toAbsolutePath().normalize()),
  val sourceEntries: List<Path> = emptyList(),
  val fragmentHost: FragmentHost? = null,
  val sourceRoots: List<Path> = emptyList(),
  val resourceIncludes: List<String> = emptyList(),
  val resourceExcludes: List<String> = emptyList(),
  val compilerPrefs: Map<String, String> = emptyMap(),
  val executionEnvironment: String? = null,
  val outputDirectory: Path? = null,
  val outputDirectoryFromBuildProperties: Boolean = false,
  /** Symbolic names listed in `additional.bundles` of the bundle's `build.properties`. */
  val additionalBundles: List<String> = emptyList()
) {
  data class FragmentHost(val symbolicName: String, val versionRange: VersionRange?)
}

data class ResolveOptions(
  val whitelistPrefixes: Set<String> = emptySet(),
  val preferWorkspace: Boolean = true,
  val includeHostsForFragments: Boolean = true,
  /** Exact bundle versions to select when a BSN has multiple matching candidates. */
  val pinnedVersions: Map<String, Version> = emptyMap(),
  /** BSNs, optionally `bsn@version`, to add after normal resolution. */
  val extraBundles: List<String> = emptyList(),
  /**
   * When set, the entry's closure also gets what Eclipse PDE's Plug-in Dependencies container adds
   * beyond the manifest. Compile classpaths only: Eclipse PDE's launch doesn't add these.
   */
  val classpathExtras: ClasspathExtras? = null
)

/**
 * The compile classpath entries Eclipse PDE adds beyond a bundle's manifest
 * (RequiredPluginsClasspathContainer): the bundles in [WorkspaceBundleDescriptor.additionalBundles],
 * the target definition's [implicitDependencies], and the JUnit 5 runtime bundles when the bundle uses
 * JUnit Jupiter.
 */
data class ClasspathExtras(
  /** Symbolic names from the target definition's `<implicitDependencies>`. */
  val implicitDependencies: List<String> = emptyList()
)

enum class BundleOrigin { WORKSPACE, TARGET }

/**
 * Public packages provided by the resolver's JDK. There is no resolved system-bundle wiring here,
 * so use its system modules as the JRE approximation. Match exact exports: the javax/jakarta
 * namespaces also contain external APIs whose missing mandatory imports must remain diagnostics.
 */
private val SYSTEM_PACKAGES: Set<String> = ModuleFinder.ofSystem().findAll()
  .flatMap { it.descriptor().exports() }
  .filterNot { it.isQualified }
  .map { it.source() }
  .toSet()

internal fun isSystemPackage(pkg: String): Boolean = pkg in SYSTEM_PACKAGES

/** The JDK provides [pkg] when it exports it and [range] admits the system bundle's 0.0.0 export. */
private fun isProvidedByJdk(pkg: String, range: VersionRange): Boolean =
  isSystemPackage(pkg) && range.includes(Version.emptyVersion)

/** Bundle the launch uses as the OSGi framework; `system.bundle` is its alias in Require-Bundle. */
private const val FRAMEWORK_SYMBOLICNAME = "org.eclipse.osgi"

// The JUnit bundles of Eclipse PDE's addJunit5RuntimeDependencies, under their Maven Central and
// Eclipse Orbit symbolic names.
private val JUNIT_5_9 = Version(5, 9, 0)
private val BELOW_JUNIT_5_9 = VersionRange("[1.0,5.9)")
private const val JUNIT4_BUNDLE = "org.junit"
private val JUNIT_4_VERSION = VersionRange("[4.0,5)")
private val JUNIT5_RUNTIME_BUNDLES = listOf(
  "org.junit",
  "junit-platform-launcher",
  "org.junit.platform.launcher",
  "junit-jupiter-engine",
  "org.junit.jupiter.engine"
)
private val JUNIT_JUPITER_API_BUNDLES = setOf("junit-jupiter-api", "org.junit.jupiter.api")

private fun requiredBundleName(bsn: String): String =
  if (bsn == SYSTEM_BUNDLE_SYMBOLICNAME) FRAMEWORK_SYMBOLICNAME else bsn

data class ResolvedBundle(
  val bsn: String,
  val version: Version,
  val path: Path,
  val origin: BundleOrigin,
  val classPathEntries: List<Path> = listOf(path),
  val sourceEntries: List<Path> = emptyList(),
  val fragmentHost: String? = null,
  val isHost: Boolean = false,
  val reexport: Boolean = false
) {
  val isWorkspace: Boolean get() = origin == BundleOrigin.WORKSPACE
}

data class UnresolvedBundle(
  val bsn: String,
  val range: VersionRange?,
  val reason: String
)

enum class ResolveProblemType { MISSING_BUNDLE, VERSION_OUT_OF_RANGE, MISSING_PACKAGE, OPTIONAL_IGNORED, FRAGMENT_HOST }

data class ResolveProblem(
  val type: ResolveProblemType,
  val symbol: String,
  val range: VersionRange? = null,
  val message: String
)

data class ResolveResult(
  val bundles: List<ResolvedBundle>,
  val imports: Map<String, VersionRange>,
  val requires: Map<String, VersionRange>,
  val unresolved: List<UnresolvedBundle> = emptyList(),
  val moduleDependencies: Set<String> = emptySet(),
  val problems: List<ResolveProblem> = emptyList()
)

object Resolver {
  fun resolve(
    target: TargetPlatformIndex,
    workspace: List<WorkspaceBundleDescriptor>,
    entry: WorkspaceBundleDescriptor,
    options: ResolveOptions = ResolveOptions()
  ): ResolveResult {
    val workspaceByBsn = workspace.groupBy { it.manifest.bundleSymbolicName?.key ?: "" }

    data class Candidate(
      val bsn: String,
      val version: Version,
      val path: Path,
      val manifest: BundleManifest,
      val origin: BundleOrigin,
      val classPathEntries: List<Path>,
      val sourceEntries: List<Path>,
      val fragmentHost: String? = null,
      val isHost: Boolean = false
    )

    fun candidateFromWorkspace(desc: WorkspaceBundleDescriptor, isHost: Boolean = false): Candidate {
      val bsn = desc.manifest.bundleSymbolicName?.key
        ?: error("Workspace bundle lacks Bundle-SymbolicName header at ${desc.path}")
      return Candidate(
        bsn = bsn,
        version = desc.manifest.bundleVersion,
        path = desc.path,
        manifest = desc.manifest,
        origin = BundleOrigin.WORKSPACE,
        classPathEntries = desc.classPathEntries.ifEmpty { listOf(desc.path) },
        sourceEntries = desc.sourceEntries,
        fragmentHost = desc.fragmentHost?.symbolicName,
        isHost = isHost
      )
    }

    fun candidateFromTarget(rb: TargetResolvedBundle, isHost: Boolean = false): Candidate {
      val bsn = rb.manifest.bundleSymbolicName?.key
        ?: error("Target bundle lacks Bundle-SymbolicName header at ${rb.location}")
      return Candidate(
        bsn = bsn,
        version = rb.manifest.bundleVersion,
        path = rb.location,
        manifest = rb.manifest,
        origin = BundleOrigin.TARGET,
        classPathEntries = computeTargetClassPathEntries(rb, target),
        sourceEntries = computeTargetSourceEntries(rb, target),
        fragmentHost = rb.manifest.fragmentHost?.key,
        isHost = isHost
      )
    }

    val unresolved = LinkedHashSet<UnresolvedBundle>()
    val directProblems = mutableListOf<ResolveProblem>()

    fun exactVersionRange(version: Version) =
      VersionRange(VersionRange.LEFT_CLOSED, version, version, VersionRange.RIGHT_CLOSED)

    fun selectExact(bsn: String, version: Version): Candidate? {
      if (options.preferWorkspace) {
        val ws = workspaceByBsn[bsn]
          ?.firstOrNull { it.manifest.bundleVersion == version }
        if (ws != null) return candidateFromWorkspace(ws)
      }

      return target.get(bsn, exactVersionRange(version))?.let { candidateFromTarget(it) }
    }

    val pinnedRangeWarnings = LinkedHashSet<String>()
    fun recordPinnedRangeWarning(bsn: String, requestedRange: VersionRange, pinnedVersion: Version) {
      val key = "$bsn|$requestedRange|$pinnedVersion"
      if (pinnedRangeWarnings.add(key)) {
        directProblems += ResolveProblem(
          type = ResolveProblemType.VERSION_OUT_OF_RANGE,
          symbol = bsn,
          range = requestedRange,
          message = "pinned version $pinnedVersion is outside the requested range; using the pin anyway"
        )
      }
    }

    fun select(bsn: String, range: VersionRange?): Candidate? {
      val pinnedVersion = options.pinnedVersions[bsn]
      if (pinnedVersion != null) {
        if (range != null && !range.includes(pinnedVersion)) {
          recordPinnedRangeWarning(bsn, range, pinnedVersion)
        }
        return selectExact(bsn, pinnedVersion)
      }

      if (options.preferWorkspace) {
        val ws = workspaceByBsn[bsn]
          ?.asSequence()
          ?.map { it to it.manifest.bundleVersion }
          ?.filter { (_, v) -> range == null || range.includes(v) }
          ?.maxByOrNull { it.second }
          ?.first
        if (ws != null) return candidateFromWorkspace(ws)
      }

      val targetBundle = target.get(bsn, range)
      return targetBundle?.let { candidateFromTarget(it) }
    }

    val selected = LinkedHashMap<String, Candidate>()
    var fragmentHostCandidate: Candidate? = null

    val manifestExportsCache = java.util.IdentityHashMap<BundleManifest, Map<String, List<Version>>>()
    fun exportsOf(manifest: BundleManifest): Map<String, List<Version>> =
      manifestExportsCache.getOrPut(manifest) { manifest.exportedPackageVersions() }

    // Any of the bundle's exports of the package counts, as in OSGi wiring.
    fun exportsInRange(manifest: BundleManifest, pkg: String, range: VersionRange): Boolean =
      exportsOf(manifest)[pkg]?.any(range::includes) == true

    val entrySymbolicName = entry.manifest.bundleSymbolicName?.key
      ?: error("Entry bundle lacks Bundle-SymbolicName header at ${entry.path}")
    selected[entrySymbolicName] = candidateFromWorkspace(entry)

    val hostPair = entry.fragmentHost?.let { it.symbolicName to it.versionRange }
      ?: entry.manifest.fragmentHostAndVersionRange()
    if (options.includeHostsForFragments && hostPair != null) {
      val (hostBsn, hostRange) = hostPair
      val host = select(hostBsn, hostRange)
      if (host != null) {
        val resolvedHost = host.copy(isHost = true)
        selected[hostBsn] = resolvedHost
        fragmentHostCandidate = resolvedHost
      } else {
        unresolved.add(UnresolvedBundle(hostBsn, hostRange, "fragmentHost"))
      }
    }

    // Expand a Require-Bundle closure. Selection is "first constraint wins", with selection split
    // from recursion (via `closureProcessed`) so a pre-selected bundle still has its own
    // requirements expanded.
    // The entry and its host are expanded by the merged direct-requirements loop below.
    // A cycle back to either must not re-enter that loop ahead of its remaining siblings.
    val closureProcessed = selected.keys.toHashSet()
    fun addRequireWithClosure(requiredBsn: String, range: VersionRange) {
      val bsn = requiredBundleName(requiredBsn)
      if (!selected.containsKey(bsn)) {
        val cand = select(bsn, range)
        if (cand == null) {
          // The framework is always present at runtime, even when the target index lacks it.
          if (requiredBsn != SYSTEM_BUNDLE_SYMBOLICNAME) {
            unresolved.add(UnresolvedBundle(bsn, range, "require-bundle"))
          }
          return
        }
        selected[bsn] = cand
      }
      if (!closureProcessed.add(bsn)) return
      val cand = selected[bsn] ?: return
      val requiresAll = if (cand.origin == BundleOrigin.WORKSPACE) {
        cand.manifest.requiredBundleAndVersion(includeOptional = true) +
          cand.manifest.reexportRequiredBundleAndVersion(includeOptional = true)
      } else {
        val nav = target.requiresByBundle()[cand.bsn]?.get(cand.version) ?: emptyMap()
        nav + cand.manifest.reexportRequiredBundleAndVersion(includeOptional = true)
      }
      requiresAll.forEach { (childBsn, childRange) -> addRequireWithClosure(childBsn, childRange) }
    }

    val requires = LinkedHashMap(entry.manifest.requiredBundleAndVersion(includeOptional = true))
    fragmentHostCandidate?.manifest?.requiredBundleAndVersion(includeOptional = true)?.forEach { (bsn, range) ->
      requires.putIfAbsent(bsn, range)
    }
    // Phase 1: lock the entry's (and fragment host's) DIRECT Require-Bundle constraints at their own
    // ranges before expanding the transitive closure. When the target ships several versions of a
    // library, a transitive path that requires it at a wider range (e.g. another bundle wanting
    // Guava 33 while this one declares `[19,20)`) would otherwise grab the global-highest version
    // first, and this bundle would compile against a newer library than its declared range binds at
    // launch -> NoSuchMethodError. Equinox wires each bundle to its own range, so the compile
    // classpath must match.
    requires.forEach { (requiredBsn, range) ->
      val bsn = requiredBundleName(requiredBsn)
      if (!selected.containsKey(bsn)) {
        select(bsn, range)?.let { selected[bsn] = it }
      }
    }
    // Phase 2: expand the full transitive closure (recurses even into phase-1-selected bundles).
    requires.forEach { (bsn, range) -> addRequireWithClosure(bsn, range) }

    val imports = LinkedHashMap(entry.manifest.importedPackageAndVersion())
    fragmentHostCandidate?.manifest?.importedPackageAndVersion()?.forEach { (pkg, range) ->
      imports.putIfAbsent(pkg, range)
    }

    data class PkgProvider(
      val bsn: String,
      val version: Version,
      val path: Path,
      val manifest: BundleManifest,
      val origin: BundleOrigin,
      val classPathEntries: List<Path>,
      val sourceEntries: List<Path>
    )

    val wsProvidersByPkg: Map<String, List<PkgProvider>> = run {
      val map = HashMap<String, MutableList<PkgProvider>>()
      workspace.forEach { desc ->
        val man = desc.manifest
        val bsn = man.bundleSymbolicName?.key ?: return@forEach
        val exp = exportsOf(man)
        exp.forEach { (pkg, _) ->
          map.computeIfAbsent(pkg) { mutableListOf() }
            .add(
              PkgProvider(
                bsn,
                man.bundleVersion,
                desc.path,
                man,
                BundleOrigin.WORKSPACE,
                desc.classPathEntries.ifEmpty { listOf(desc.path) },
                desc.sourceEntries
              )
            )
        }
      }
      map
    }

    fun providerToCandidate(provider: PkgProvider) = Candidate(
      bsn = provider.bsn,
      version = provider.version,
      path = provider.path,
      manifest = provider.manifest,
      origin = provider.origin,
      classPathEntries = provider.classPathEntries,
      sourceEntries = provider.sourceEntries,
      fragmentHost = provider.manifest.fragmentHost?.key
    )

    // If the provider's BSN is pinned, the pinned version replaces the candidate — but only if
    // it still exports the package within the requested range; otherwise the candidate is
    // rejected (a pin must not silently satisfy an import it cannot actually provide).
    fun applyPin(candidate: Candidate, pkg: String, range: VersionRange): Candidate? {
      val pinnedVersion = options.pinnedVersions[candidate.bsn] ?: return candidate
      val pinned = selectExact(candidate.bsn, pinnedVersion) ?: return null
      return if (exportsInRange(pinned.manifest, pkg, range)) pinned else null
    }

    // Provider of an imported package: workspace exporters first, then target exporters ordered
    // by bundle version descending (symbolic name as deterministic tie-break). The target lookup
    // enumerates EVERY exporter of the package — unlike a version-keyed map, two bundles
    // exporting the same package at the same bundle version don't shadow each other; the first
    // whose export version satisfies the range (and survives pinning) wins.
    fun findProviderForPackage(pkg: String, range: VersionRange): Candidate? {
      if (options.preferWorkspace) {
        val ws = wsProvidersByPkg[pkg]
          ?.asSequence()
          ?.filter { provider -> exportsInRange(provider.manifest, pkg, range) }
          ?.maxByOrNull { it.version }
        if (ws != null) {
          val pinned = applyPin(providerToCandidate(ws), pkg, range)
          if (pinned != null) return pinned
        }
      }

      val providers = target.exportedBundlesByPackage()[pkg] ?: return null
      return providers.asSequence().mapNotNull { rb ->
        if (!exportsInRange(rb.manifest, pkg, range)) return@mapNotNull null
        applyPin(candidateFromTarget(rb), pkg, range)
      }.firstOrNull()
    }

    // Requirements-closure fixpoint, approximating Eclipse PDE's
    // DependencyManager.findRequirementsClosure: every selected bundle's Import-Package,
    // Require-Bundle, and Fragment-Host dependencies are followed until the selection is stable,
    // so e.g. junit-jupiter-api -> org.opentest4j (a package a closure member only Imports) lands
    // on the compile classpath instead of ecj reporting "indirectly referenced from required
    // type". Unlike Eclipse PDE there is no resolved Equinox wiring state to read exporters from,
    // so each package's provider is re-derived (workspace first, pins honored, then highest
    // in-range export). An import is satisfied only by its resolved provider: an unrelated
    // selected bundle exporting the same package does not mask it — if the provider is already
    // selected nothing is added, otherwise it joins the selection. Optional imports are followed
    // like Eclipse PDE's INCLUDE_OPTIONAL_DEPENDENCIES build closure; an unsatisfiable optional
    // import is skipped silently.
    // An import of a package the resolver's JDK system modules export is provided by the JDK
    // when its range admits the system bundle's unversioned (0.0.0) export, as Equinox wires it
    // at runtime. No target exporter is pulled in for it: an Orbit jar such as javax.xml 1.3.4
    // on the classpath next to the java.xml module makes ecj report the package as accessible
    // from more than one module. A range the JDK cannot satisfy (e.g. javax.xml.parsers
    // [1.3,2.0)) still resolves to a bundle, and a javax.* package the JDK does not export (e.g.
    // javax.servlet) resolves normally. Unsatisfiable JDK-package imports are skipped silently.
    val closureExpanded = HashSet<String>()
    fun expandClosure() {
      while (true) {
        val pending = selected.keys.filter { it !in closureExpanded }
        if (pending.isEmpty()) break
        pending.forEach { bsn ->
          closureExpanded.add(bsn)
          val cand = selected[bsn] ?: return@forEach
          val manifest = cand.manifest

          // A fragment pulled into the closure needs its host on the classpath (the entry's own
          // host was already handled above, gated by includeHostsForFragments).
          if (bsn != entrySymbolicName) {
            manifest.fragmentHostAndVersionRange()?.let { (hostBsn, hostRange) ->
              if (!selected.containsKey(hostBsn)) {
                val host = select(hostBsn, hostRange)
                if (host != null) selected[hostBsn] = host
                else unresolved.add(UnresolvedBundle(hostBsn, hostRange, "fragmentHost"))
              }
            }
          }

          // Bundles that entered the selection via Import-Package still bring their own
          // Require-Bundle closure (idempotent for bundles the require phase already expanded).
          addRequireWithClosure(bsn, exactVersionRange(cand.version))

          val mandatoryImports = manifest.importedPackageAndVersion()
          manifest.importedPackageAndVersion(includeOptional = true)
            .filterNot { (pkg, range) -> isProvidedByJdk(pkg, range) }
            .forEach forEachPkg@{ (pkg, range) ->
              val provider = findProviderForPackage(pkg, range)
              if (provider == null) {
                if (pkg in mandatoryImports && !isSystemPackage(pkg)) {
                  val reason =
                    if (bsn == entrySymbolicName || bsn == hostPair?.first) "import-package"
                    else "import-package-indirect"
                  unresolved.add(UnresolvedBundle(pkg, range, reason))
                }
                return@forEachPkg
              }
              // Only the resolved provider satisfies the import; if it is already selected
              // (possibly at another version — consistency first) there is nothing to add.
              if (!selected.containsKey(provider.bsn)) {
                selected[provider.bsn] = provider
              }
            }
        }
      }
    }
    expandClosure()

    options.classpathExtras?.let { extras ->
      // Eclipse PDE's RequiredPluginsClasspathContainer adds these after the manifest's
      // dependencies, in this order. Each bundle keeps one version: one the manifest closure
      // already selected stays, where Eclipse PDE could list a second version next to it.
      fun addExtraBundle(id: String) {
        val bsn = requiredBundleName(id.trim())
        if (bsn.isEmpty() || selected.containsKey(bsn)) return
        // addExtraModel takes PluginRegistry.findModel(id): a workspace bundle, else the highest
        // version, whatever its range. One it doesn't find is skipped without a problem.
        select(bsn, null)?.let { selected[bsn] = it }
      }

      // The bundles Eclipse PDE has added by the time it looks for JUnit (its `added` set): the entry,
      // its host, the bundles both require with those they re-export, the providers of the packages
      // both import, and the additional bundles with those they re-export. Not the rest of the closure.
      fun directBundles(): Set<String> {
        val direct = linkedSetOf(entrySymbolicName)
        fun addWithReexports(id: String) {
          val bsn = requiredBundleName(id.trim())
          val cand = selected[bsn] ?: return
          if (!direct.add(bsn)) return
          cand.manifest.reexportRequiredBundleAndVersion(includeOptional = true).keys.forEach(::addWithReexports)
        }
        hostPair?.first?.let(::addWithReexports)
        requires.keys.forEach(::addWithReexports)
        entry.additionalBundles.forEach(::addWithReexports)
        listOfNotNull(entry.manifest, fragmentHostCandidate?.manifest).forEach { manifest ->
          manifest.importedPackageAndVersion(includeOptional = true)
            .filterNot { (pkg, range) -> isProvidedByJdk(pkg, range) }
            .forEach { (pkg, range) ->
              findProviderForPackage(pkg, range)?.bsn?.takeIf(selected::containsKey)?.let(direct::add)
            }
        }
        return direct
      }

      fun providesCapability(manifest: BundleManifest, requirement: CapabilityClause, filter: Filter?): Boolean =
        manifest.provideCapabilityClauses().any { capability ->
          capability.namespace == requirement.namespace && (filter == null || filter.matches(capability.attribute))
        }

      // A provider of a Require-Capability requirement: a workspace bundle first, else the highest version.
      fun findCapabilityProvider(requirement: CapabilityClause, filter: Filter?): Candidate? {
        if (options.preferWorkspace) {
          workspace.filter { providesCapability(it.manifest, requirement, filter) }
            .maxByOrNull { it.manifest.bundleVersion }
            ?.let { return candidateFromWorkspace(it) }
        }
        return target.providersByCapabilityNamespace()[requirement.namespace].orEmpty()
          .map { (rb, _) -> rb }
          .distinct()
          .filter { rb ->
            val pinned = rb.manifest.bundleSymbolicName?.key?.let(options.pinnedVersions::get)
            (pinned == null || pinned == rb.manifest.bundleVersion) &&
              providesCapability(rb.manifest, requirement, filter)
          }
          .maxByOrNull { it.manifest.bundleVersion }
          ?.let { candidateFromTarget(it) }
      }

      // DependencyManager.findRequirementsClosure with INCLUDE_OPTIONAL_DEPENDENCIES: everything the
      // roots require, over every wire, so also Require-Capability (from JUnit 5.9 on, junit-jupiter-api
      // requires its engine that way, and the engine the launcher). A bundle the closure already selected
      // keeps its version. Without the system bundle, as collectRequirements drops it.
      fun requirementsClosure(roots: List<Candidate>): List<Candidate> {
        val reached = LinkedHashMap<String, Candidate>()
        val queue = ArrayDeque<Candidate>()
        fun reach(bsn: String, provider: () -> Candidate?) {
          if (reached.containsKey(bsn)) return
          val cand = selected[bsn] ?: provider() ?: return
          reached[bsn] = cand
          queue += cand
        }
        roots.forEach { root -> reach(root.bsn) { root } }
        while (queue.isNotEmpty()) {
          val manifest = queue.removeFirst().manifest
          manifest.fragmentHostAndVersionRange()?.let { (hostBsn, hostRange) ->
            reach(hostBsn) { select(hostBsn, hostRange) }
          }
          manifest.requiredBundleAndVersion(includeOptional = true).forEach { (requiredBsn, range) ->
            val bsn = requiredBundleName(requiredBsn)
            reach(bsn) { select(bsn, range) }
          }
          manifest.importedPackageAndVersion(includeOptional = true)
            .filterNot { (pkg, range) -> isProvidedByJdk(pkg, range) }
            .forEach { (pkg, range) ->
              findProviderForPackage(pkg, range)?.let { provider -> reach(provider.bsn) { provider } }
            }
          manifest.requireCapabilityClauses(includeOptional = true).forEach { requirement ->
            val filter = requirement.directive[FILTER_DIRECTIVE]?.let {
              runCatching { FrameworkUtil.createFilter(it) }.getOrNull() ?: return@forEach
            }
            if (reached.values.any { providesCapability(it.manifest, requirement, filter) }) return@forEach
            findCapabilityProvider(requirement, filter)?.let { provider -> reach(provider.bsn) { provider } }
          }
        }
        return reached.values.filter { it.bsn != FRAMEWORK_SYMBOLICNAME }
      }

      // addJunit5RuntimeDependencies: the bundles JUnit 5 needs to run in Eclipse but not to compile.
      fun junit5RuntimeBundles(): List<Candidate> {
        val direct = directBundles()
        val jupiter = direct.mapNotNull(selected::get)
          .filter { it.bsn in JUNIT_JUPITER_API_BUNDLES }
          .maxByOrNull { it.version } ?: return emptyList()
        val requirements = if (jupiter.version < JUNIT_5_9) {
          // Below 5.9 the JUnit bundles don't require their engine and launcher in a version.
          requirementsClosure(JUNIT5_RUNTIME_BUNDLES.mapNotNull { selected[it] ?: select(it, BELOW_JUNIT_5_9) })
        } else {
          val junit4 = listOfNotNull(selected[JUNIT4_BUNDLE] ?: select(JUNIT4_BUNDLE, JUNIT_4_VERSION))
          (requirementsClosure(listOf(jupiter)) + requirementsClosure(junit4)).distinctBy { it.bsn }
        }
        // Never extend the classpath of a JUnit bundle.
        if (requirements.any { it.bsn == entrySymbolicName }) return emptyList()
        return requirements
      }

      entry.additionalBundles.forEach(::addExtraBundle)
      expandClosure()
      junit5RuntimeBundles().forEach { selected.putIfAbsent(it.bsn, it) }
      extras.implicitDependencies.forEach(::addExtraBundle)
      expandClosure()
    }

    if (options.whitelistPrefixes.isNotEmpty()) {
      target.bundlesByBsn().keys.forEach { bsn ->
        if (!selected.containsKey(bsn) && options.whitelistPrefixes.any { bsn.startsWith(it) }) {
          select(bsn, null)?.let { selected[bsn] = it }
        }
      }
    }

    fun toResolved(c: Candidate) = ResolvedBundle(
      bsn = c.bsn,
      version = c.version,
      path = c.path,
      origin = c.origin,
      classPathEntries = c.classPathEntries,
      sourceEntries = c.sourceEntries,
      fragmentHost = c.fragmentHost,
      isHost = c.isHost
    )

    val bundles = mutableListOf<ResolvedBundle>()
    val hostBsn = hostPair?.first
    if (hostBsn != null) selected[hostBsn]?.let { bundles.add(toResolved(it)) }
    selected.forEach { (bsn, cand) ->
      if (bsn != hostBsn) bundles.add(toResolved(cand))
    }

    options.extraBundles.forEach { spec ->
      val at = spec.indexOf('@')
      val bsn = (if (at >= 0) spec.substring(0, at) else spec).trim()
      if (bsn.isEmpty()) return@forEach
      val cand = if (at >= 0) {
        val version = runCatching { Version.parseVersion(spec.substring(at + 1).trim()) }.getOrNull()
        if (version == null) {
          unresolved.add(UnresolvedBundle(bsn, null, "extra-bundle"))
          return@forEach
        }
        workspaceByBsn[bsn]
          ?.firstOrNull { it.manifest.bundleVersion == version }
          ?.let { candidateFromWorkspace(it) }
          ?: target.get(bsn, exactVersionRange(version))
            ?.let { candidateFromTarget(it) }
      } else {
        select(bsn, null)
      }
      if (cand != null) bundles.add(toResolved(cand))
      else unresolved.add(UnresolvedBundle(bsn, null, "extra-bundle"))
    }

    val moduleDependencies = bundles
      .filter { it.isWorkspace }
      .map { it.bsn }
      .toMutableSet()
      .apply { remove(entrySymbolicName) }
      .toSet()

    val problems = directProblems + unresolved.map { u ->
      val type = when (u.reason) {
        "fragmentHost" -> ResolveProblemType.FRAGMENT_HOST
        "import-package", "import-package-indirect" -> ResolveProblemType.MISSING_PACKAGE
        else -> ResolveProblemType.MISSING_BUNDLE
      }
      ResolveProblem(type, u.bsn, u.range, u.reason)
    }

    return ResolveResult(
      bundles = bundles,
      imports = imports,
      requires = requires,
      unresolved = unresolved.toList(),
      moduleDependencies = moduleDependencies,
      problems = problems
    )
  }

  private fun computeTargetClassPathEntries(rb: TargetResolvedBundle, target: TargetPlatformIndex): List<Path> {
    val manifest = rb.manifest
    val base = rb.location.toAbsolutePath().normalize()
    val entries = mutableListOf(base)
    manifest.bundleClassPath?.keys
      ?.filter { it != "." }
      ?.forEach { entry ->
        if (rb.isDirectory) {
          val resolved = base.resolve(entry).normalize()
          if (Files.exists(resolved)) entries.add(resolved)
        }
        // For jar bundles we currently expose only the jar itself.
      }

    // Attach host fragments (e.g., platform-specific SWT) to the classpath.
    val hostBsn = manifest.bundleSymbolicName?.key
    val hostVersion = manifest.bundleVersion
    if (hostBsn != null) {
      target.bundlesByBsn().values.forEach { nav ->
        nav.values.forEach { frag ->
          val hostPair = frag.manifest.fragmentHostAndVersionRange() ?: return@forEach
          val (fragmentHostBsn, fragmentHostRange) = hostPair
          if (fragmentHostBsn == hostBsn && fragmentHostRange.includes(hostVersion)) {
            val fragBase = frag.location.toAbsolutePath().normalize()
            entries.add(fragBase)
            frag.manifest.bundleClassPath?.keys
              ?.filter { it != "." }
              ?.forEach { entry ->
                if (frag.isDirectory) {
                  val resolved = fragBase.resolve(entry).normalize()
                  if (Files.exists(resolved)) entries.add(resolved)
                }
                // For jar fragments the jar itself already covers Bundle-ClassPath contents.
              }
          }
        }
      }
    }

    return entries.distinct()
  }

  /**
   * The `<bsn>.source` bundle of exactly this version, as Eclipse PDE's
   * BundleManifestSourceLocationManager matches it: source of another version would show wrong lines.
   */
  private fun computeTargetSourceEntries(rb: TargetResolvedBundle, target: TargetPlatformIndex): List<Path> {
    val bsn = rb.manifest.bundleSymbolicName?.key ?: return emptyList()
    val exact = target.bundlesByBsn()["$bsn.source"]?.get(rb.manifest.bundleVersion) ?: return emptyList()
    return listOf(exact.location.toAbsolutePath().normalize())
  }
}
