package cn.varsa.pde.resolver.algo

import cn.varsa.pde.resolver.index.ResolvedBundle
import cn.varsa.pde.resolver.index.TargetPlatformIndex
import cn.varsa.pde.resolver.manifest.BundleManifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.osgi.framework.Constants.BUNDLE_SYMBOLICNAME
import org.osgi.framework.Constants.BUNDLE_VERSION
import org.osgi.framework.Constants.EXPORT_PACKAGE
import org.osgi.framework.Constants.IMPORT_PACKAGE
import org.osgi.framework.Constants.PROVIDE_CAPABILITY
import org.osgi.framework.Constants.REQUIRE_BUNDLE
import org.osgi.framework.Constants.REQUIRE_CAPABILITY
import org.osgi.framework.Version
import java.nio.file.Paths
import java.util.NavigableMap
import java.util.TreeMap

/** The compile classpath entries Eclipse PDE adds beyond the manifest ([ClasspathExtras]). */
class ResolverClasspathExtrasTest {

  private fun bm(vararg pairs: Pair<String, String>) = BundleManifest.parse(mapOf(*pairs))

  private fun rb(bsn: String, ver: String, vararg headers: Pair<String, String>) = ResolvedBundle(
    location = Paths.get("/tmp/$bsn-$ver"),
    manifest = bm(BUNDLE_SYMBOLICNAME to bsn, BUNDLE_VERSION to ver, *headers),
    isDirectory = false
  )

  private fun wbd(bsn: String, ver: String, vararg headers: Pair<String, String>, additionalBundles: List<String> = emptyList()) =
    WorkspaceBundleDescriptor(
      path = Paths.get("/workspace/$bsn-$ver"),
      manifest = bm(BUNDLE_SYMBOLICNAME to bsn, BUNDLE_VERSION to ver, *headers),
      additionalBundles = additionalBundles
    )

  private fun tpIndex(vararg bundles: ResolvedBundle): TargetPlatformIndex {
    val byBsn: MutableMap<String, NavigableMap<Version, ResolvedBundle>> = hashMapOf()
    bundles.forEach { b -> byBsn.computeIfAbsent(b.manifest.bundleSymbolicName?.key!!) { TreeMap() }[b.manifest.bundleVersion] = b }
    return TargetPlatformIndex(byBsn)
  }

  private val extras = ResolveOptions(classpathExtras = ClasspathExtras())

  private fun ResolveResult.versionOf(bsn: String): Version? = bundles.singleOrNull { it.bsn == bsn }?.version

  private fun ResolveResult.bsns(): List<String> = bundles.map { it.bsn }

  // JUnit 5.12 as Maven Central ships it: from 5.9 on the API requires its engine and the engine the
  // launcher through Require-Capability, each in its own version.
  private val junit512 = arrayOf(
    rb(
      "junit-jupiter-api", "5.12.2",
      EXPORT_PACKAGE to "org.junit.jupiter.api;version=\"5.12.2\"",
      IMPORT_PACKAGE to "org.opentest4j;version=\"[1.3,2)\"",
      REQUIRE_CAPABILITY to "org.junit.platform.engine;filter:=\"(&(org.junit.platform.engine=junit-jupiter)" +
        "(version>=5.12.2)(!(version>=6)))\";effective:=active,osgi.ee;filter:=\"(&(osgi.ee=JavaSE)(version=1.8))\""
    ),
    rb(
      "junit-jupiter-engine", "5.12.2",
      IMPORT_PACKAGE to "org.junit.jupiter.api;version=\"[5.12,6)\",org.junit.platform.engine;version=\"[1.12,2)\"",
      PROVIDE_CAPABILITY to "org.junit.platform.engine;org.junit.platform.engine=junit-jupiter;version:Version=\"5.12.2\"",
      REQUIRE_CAPABILITY to "org.junit.platform.launcher;filter:=\"(&(org.junit.platform.launcher=junit-platform-launcher)" +
        "(version>=1.12.2)(!(version>=2)))\";effective:=active"
    ),
    rb("junit-platform-engine", "1.12.2", EXPORT_PACKAGE to "org.junit.platform.engine;version=\"1.12.2\""),
    rb(
      "junit-platform-launcher", "1.12.2",
      PROVIDE_CAPABILITY to "org.junit.platform.launcher;org.junit.platform.launcher=junit-platform-launcher;version:Version=\"1.12.2\""
    ),
    rb("org.opentest4j", "1.3.0", EXPORT_PACKAGE to "org.opentest4j;version=\"1.3.0\""),
    rb("org.junit", "4.13.2", REQUIRE_BUNDLE to "org.hamcrest.core"),
    rb("org.hamcrest.core", "2.2.0")
  )

  // JUnit 5.8 bundles: no requirement on the engine or launcher.
  private val junit58 = arrayOf(
    rb("junit-jupiter-api", "5.8.2", EXPORT_PACKAGE to "org.junit.jupiter.api;version=\"5.8.2\""),
    rb("junit-jupiter-engine", "5.8.2", REQUIRE_BUNDLE to "junit-platform-engine;bundle-version=\"[1.8,2)\""),
    rb("junit-platform-engine", "1.8.2"),
    rb("junit-platform-launcher", "1.8.2"),
    rb("org.junit", "4.13.2", REQUIRE_BUNDLE to "org.hamcrest.core"),
    rb("org.hamcrest.core", "2.2.0")
  )

  @Test
  fun additionalBundles_joinWithTheirDependencies_onlyWithClasspathExtras() {
    val target = tpIndex(
      rb("extra", "1.0.0", REQUIRE_BUNDLE to "extra.dep"),
      rb("extra", "2.0.0", REQUIRE_BUNDLE to "extra.dep"),
      rb("extra.dep", "1.0.0")
    )
    val entry = wbd("a", "1.0.0", additionalBundles = listOf("extra"))

    val result = Resolver.resolve(target, emptyList(), entry, extras)
    // PluginRegistry.findModel(id): the highest version, whatever range.
    assertEquals(Version("2.0.0"), result.versionOf("extra"))
    assertEquals(Version("1.0.0"), result.versionOf("extra.dep"))

    assertEquals(listOf("a"), Resolver.resolve(target, emptyList(), entry).bsns())
  }

  @Test
  fun additionalBundles_preferWorkspace_andKeepTheManifestSelection() {
    val target = tpIndex(rb("lib", "1.0.0"), rb("lib", "2.0.0"), rb("tool", "3.0.0"))
    val workspace = listOf(wbd("tool", "1.0.0"))
    val entry = wbd(
      "a", "1.0.0", REQUIRE_BUNDLE to "lib;bundle-version=\"[1,2)\"",
      additionalBundles = listOf("lib", "tool", "a", "missing")
    )

    val result = Resolver.resolve(target, workspace, entry, extras)

    assertEquals(Version("1.0.0"), result.versionOf("lib"))
    assertEquals(BundleOrigin.WORKSPACE, result.bundles.single { it.bsn == "tool" }.origin)
    assertEquals(setOf("tool"), result.moduleDependencies)
    assertEquals(listOf("a", "lib", "tool"), result.bsns())
  }

  @Test
  fun implicitDependencies_joinEveryBundle() {
    val target = tpIndex(rb("implicit", "1.0.0", IMPORT_PACKAGE to "q"), rb("q.provider", "1.0.0", EXPORT_PACKAGE to "q"))
    val entry = wbd("a", "1.0.0")

    val result = Resolver.resolve(
      target, emptyList(), entry, ResolveOptions(classpathExtras = ClasspathExtras(implicitDependencies = listOf("implicit")))
    )

    assertEquals(listOf("a", "implicit", "q.provider"), result.bsns())
  }

  @Test
  fun junit5_fromVersion59_addsTheCapabilityClosureAndJUnit4() {
    val target = tpIndex(
      *junit512,
      // Not required by anything: the closure follows the API's version-specific engine requirement.
      rb(
        "junit-jupiter-engine", "6.0.0",
        PROVIDE_CAPABILITY to "org.junit.platform.engine;org.junit.platform.engine=junit-jupiter;version:Version=\"6.0.0\""
      )
    )
    val entry = wbd("a.tests", "1.0.0", REQUIRE_BUNDLE to "junit-jupiter-api;bundle-version=\"[5.7,6)\"")

    val result = Resolver.resolve(target, emptyList(), entry, extras)

    assertEquals(
      listOf(
        "a.tests", "junit-jupiter-api", "org.opentest4j",
        "junit-jupiter-engine", "junit-platform-engine", "junit-platform-launcher", "org.junit", "org.hamcrest.core"
      ),
      result.bsns()
    )
    assertEquals(Version("5.12.2"), result.versionOf("junit-jupiter-engine"))
    assertEquals(listOf("a.tests", "junit-jupiter-api", "org.opentest4j"), Resolver.resolve(target, emptyList(), entry).bsns())
  }

  @Test
  fun junit5_below59_addsTheRuntimeBundlesBelow59() {
    val target = tpIndex(
      *junit58,
      rb("junit-jupiter-engine", "5.12.2"),
      rb("junit-platform-launcher", "6.0.0")
    )
    val entry = wbd("a.tests", "1.0.0", IMPORT_PACKAGE to "org.junit.jupiter.api")

    val result = Resolver.resolve(target, emptyList(), entry, extras)

    assertEquals(
      setOf("a.tests", "junit-jupiter-api", "org.junit", "org.hamcrest.core", "junit-platform-launcher", "junit-jupiter-engine", "junit-platform-engine"),
      result.bsns().toSet()
    )
    assertEquals(Version("5.8.2"), result.versionOf("junit-jupiter-engine"))
    assertEquals(Version("1.8.2"), result.versionOf("junit-platform-launcher"))
  }

  @Test
  fun junit5_isNotAddedToAJUnitBundle() {
    val target = tpIndex(*junit512)
    val entry = wbd(
      "junit-platform-launcher", "1.12.2", REQUIRE_BUNDLE to "junit-jupiter-api",
      PROVIDE_CAPABILITY to "org.junit.platform.launcher;org.junit.platform.launcher=junit-platform-launcher;version:Version=\"1.12.2\""
    )

    val result = Resolver.resolve(target, emptyList(), entry, extras)

    assertEquals(listOf("junit-platform-launcher", "junit-jupiter-api", "org.opentest4j"), result.bsns())
  }

  @Test
  fun junit5_onlyForJupiterTheBundleUsesDirectly() {
    val target = tpIndex(
      *junit512,
      rb("testutil", "1.0.0", REQUIRE_BUNDLE to "junit-jupiter-api"),
      rb("testutil.reexport", "1.0.0", REQUIRE_BUNDLE to "junit-jupiter-api;visibility:=reexport")
    )

    val transitive = Resolver.resolve(target, emptyList(), wbd("a.tests", "1.0.0", REQUIRE_BUNDLE to "testutil"), extras)
    assertNull(transitive.versionOf("junit-jupiter-engine"))

    val reexported = Resolver.resolve(target, emptyList(), wbd("b.tests", "1.0.0", REQUIRE_BUNDLE to "testutil.reexport"), extras)
    assertEquals(Version("5.12.2"), reexported.versionOf("junit-jupiter-engine"))

    val additional = Resolver.resolve(target, emptyList(), wbd("c.tests", "1.0.0", additionalBundles = listOf("junit-jupiter-api")), extras)
    assertEquals(Version("5.12.2"), additional.versionOf("junit-jupiter-engine"))
  }

  @Test
  fun junit5_implicitDependencyOnJupiterDoesNotTriggerIt() {
    // addJunit5RuntimeDependencies runs before addImplicitDependencies.
    val target = tpIndex(*junit512)
    val result = Resolver.resolve(
      target, emptyList(), wbd("a", "1.0.0"),
      ResolveOptions(classpathExtras = ClasspathExtras(implicitDependencies = listOf("junit-jupiter-api")))
    )

    assertEquals(Version("5.12.2"), result.versionOf("junit-jupiter-api"))
    assertNull(result.versionOf("junit-jupiter-engine"))
  }

  @Test
  fun nothingChangesWhenNoExtraApplies() {
    val target = tpIndex(*junit512, rb("lib", "1.0.0", IMPORT_PACKAGE to "org.opentest4j"))
    val entry = wbd("a", "1.0.0", REQUIRE_BUNDLE to "lib", IMPORT_PACKAGE to "org.opentest4j")

    val plain = Resolver.resolve(target, emptyList(), entry)
    val withExtras = Resolver.resolve(target, emptyList(), entry, extras)

    assertEquals(plain, withExtras)
    assertFalse(withExtras.bundles.any { it.bsn.startsWith("junit") })
  }
}
