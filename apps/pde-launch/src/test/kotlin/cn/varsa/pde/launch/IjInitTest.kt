package cn.varsa.pde.launch

import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.Attributes
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class IjInitTest {
  @Test
  fun `copyIjTemplate creates expected files`() {
    val targetDir = Files.createTempDirectory("ij-init-template")
    IjInit.copyIjTemplate(targetDir, "ij-project")

    assertTrue(Files.isDirectory(targetDir.resolve(".idea")))
    assertTrue(Files.isDirectory(targetDir.resolve("src")))
    assertTrue(Files.isRegularFile(targetDir.resolve(".gitignore")))

    val gitignore = Files.readString(targetDir.resolve(".gitignore"))
    assertTrue(gitignore.contains("### IntelliJ IDEA ###"))

    val workspace = Files.readString(targetDir.resolve(".idea/workspace.xml"))
    assertTrue(workspace.contains("ProjectViewState"))

    val vcs = Files.readString(targetDir.resolve(".idea/vcs.xml"))
    assertTrue(!vcs.contains("<mapping"))

    val eclipsePartial = Files.readString(targetDir.resolve(".idea/eclipse-partial.xml"))
    assertTrue(eclipsePartial.contains("location=\"\$PROJECT_DIR\$/../.target/p2/"))
    assertTrue(!eclipsePartial.contains("launcherJar"))

    listOf(workspace, vcs, eclipsePartial).forEach { contents ->
      assertTrue(!contents.contains("\$USER_HOME\$"))
      assertTrue(!contents.contains("/home/"))
      assertTrue(!contents.contains("accountId"))
    }

    val module = Files.readString(targetDir.resolve("ij-project.iml"))
    assertTrue(module.contains("excludeFolder"))
  }

  @Test
  fun `updateEclipseTargetLocation replaces profile location`() {
    val targetDir = Files.createTempDirectory("ij-init-target")
    IjInit.copyIjTemplate(targetDir, "ij-project")

    IjInit.updateEclipseTargetLocation(targetDir, "/opt/knime/target/profile.profile")

    val updated = Files.readString(targetDir.resolve(".idea/eclipse-partial.xml"))
    assertTrue(updated.contains("location=\"/opt/knime/target/profile.profile\""))
  }

  @Test
  fun `updateEclipseFormatterConfig writes formatter settings`() {
    val targetDir = Files.createTempDirectory("ij-init-formatter")
    IjInit.copyIjTemplate(targetDir, "ij-project")

    IjInit.updateEclipseFormatterConfig(targetDir, "/opt/knime/org.eclipse.jdt.core.prefs")

    val formatter = Files.readString(targetDir.resolve(".idea/eclipseCodeFormatter.xml"))
    assertTrue(formatter.contains("pathToConfigFileJava"))
    assertTrue(formatter.contains("/opt/knime/org.eclipse.jdt.core.prefs"))
    assertTrue(formatter.contains("EclipseCodeFormatterProjectSettings"))
  }

  @Test
  fun `normalizeProfilePath trims trailing separator`() {
    assertEquals("/opt/knime/target/profile.profile", IjInit.normalizeProfilePath("/opt/knime/target/profile.profile/"))
  }

  @Test
  fun `resolveProfilePath resolves relative paths`() {
    val baseDir = Files.createTempDirectory("ij-init-profile")
    val relative = "target/p2/org.eclipse.equinox.p2.engine/profileRegistry/profile.profile"
    val expected = baseDir.resolve(relative).normalize().toString()
    assertEquals(expected, IjInit.resolveProfilePath(baseDir, relative))
  }

  @Test
  fun `initIjProjectFromConfig defaults profile path to issue dir`() {
    val issueDir = Files.createTempDirectory("ij-init-issue")
    Files.writeString(issueDir.resolve("issue.yaml"), "id: EX-9\n")
    val configDir = issueDir.resolve("config")
    Files.createDirectories(configDir)
    val repoDir = configDir.resolve("knime-core").resolve("org.knime.core")
    Files.createDirectories(repoDir.resolve("src"))
    val configPath = configDir.resolve("pde.yaml")
    Files.writeString(
      configPath,
        """
        target: {}
        bundles:
          - path: knime-core/org.knime.core
      """.trimIndent()
    )
    val profileDir = configDir
      .resolve("target")
      .resolve("p2")
      .resolve("org.eclipse.equinox.p2.engine")
      .resolve("profileRegistry")
      .resolve("profile.profile")
    Files.createDirectories(profileDir)
    val issueProfileDir = issueDir
      .resolve(".target")
      .resolve("p2")
      .resolve("org.eclipse.equinox.p2.engine")
      .resolve("profileRegistry")
      .resolve("profile.profile")
    Files.createDirectories(issueProfileDir)

    IjInit.initIjProjectFromConfig(configPath, issueDir)

    val eclipsePartial = Files.readString(issueDir.resolve("ij-project/.idea/eclipse-partial.xml"))
    val expected = "\$PROJECT_DIR\$/../.target/p2/org.eclipse.equinox.p2.engine/profileRegistry/profile.profile"
    assertTrue(eclipsePartial.contains("location=\"${expected}\""))
    assertTrue(!eclipsePartial.contains("launcherJar"))
  }

  @Test
  fun `initIjProjectFromConfig uses capitalised profile directory when it exists`() {
    val issueDir = Files.createTempDirectory("ij-init-issue-case")
    Files.writeString(issueDir.resolve("issue.yaml"), "id: EX-9\n")
    val repoDir = issueDir.resolve("knime-core").resolve("org.knime.core")
    Files.createDirectories(repoDir.resolve("src"))
    val configPath = issueDir.resolve("pde.yaml")
    Files.writeString(
      configPath,
      """
        target: {}
        bundles:
          - path: knime-core/org.knime.core
      """.trimIndent()
    )
    val profileDir = issueDir
      .resolve(".target")
      .resolve("p2")
      .resolve("org.eclipse.equinox.p2.engine")
      .resolve("profileRegistry")
      .resolve("profile.Profile")
    Files.createDirectories(profileDir)

    IjInit.initIjProjectFromConfig(configPath, issueDir)

    val eclipsePartial = Files.readString(issueDir.resolve("ij-project/.idea/eclipse-partial.xml"))
    val expected = "\$PROJECT_DIR\$/../.target/p2/org.eclipse.equinox.p2.engine/profileRegistry/profile.Profile"
    assertTrue(eclipsePartial.contains("location=\"${expected}\""))
  }

  @Test
  fun `initIjProjectFromConfig writes module files`() {
    val baseDir = Files.createTempDirectory("ij-init-config")
    Files.writeString(baseDir.resolve("issue.yaml"), "id: EX-9\n")
    val configPath = baseDir.resolve("pde.yaml")
    val repoDir = baseDir.resolve("knime-core").resolve("org.knime.core")
    Files.createDirectories(repoDir.resolve("src"))
    Files.writeString(repoDir.resolve("package.json"), "{}")
    Files.writeString(
      configPath,
      """
        bundles:
          - path: knime-core/org.knime.core
      """.trimIndent()
    )

    IjInit.initIjProjectFromConfig(configPath)

    val moduleFile = baseDir.resolve("ij-project/ij-module-files/org.knime.core.iml")
    assertTrue(Files.exists(moduleFile))
    val moduleContents = Files.readString(moduleFile)
    val expectedRoot = "file://\$MODULE_DIR\$/../../knime-core/org.knime.core"
    assertTrue(moduleContents.contains("content url=\"${expectedRoot}\""))
    assertTrue(moduleContents.contains("sourceFolder url=\"${expectedRoot}/src\""))
    assertTrue(moduleContents.contains("excludeFolder url=\"${expectedRoot}/node_modules\""))
    assertTrue(moduleContents.contains("type=\"cn.varsa.idea.pde.tools.plugin\""))
    assertTrue(moduleContents.contains("name=\"PDE Tools\""))
    assertTrue(!moduleContents.contains("//src"))
    assertTrue(!moduleContents.contains("//node_modules"))
    val modulesXml = Files.readString(baseDir.resolve("ij-project/.idea/modules.xml"))
    assertTrue(modulesXml.contains("EX-9.iml"))
    assertTrue(modulesXml.contains("org.knime.core.iml"))
  }

  @Test
  fun `initIjProjectFromConfig writes launcher formatter and vcs settings`() {
    val rootDir = Files.createTempDirectory("ij-init-root")
    val issueDir = rootDir.resolve("todo_EX-9-example")
    Files.createDirectories(issueDir)
    Files.writeString(issueDir.resolve("issue.yaml"), "id: EX-9\n")
    Files.writeString(rootDir.resolve("org.eclipse.jdt.core.prefs"), "eclipse.preferences.version=1\n")
    val bundlePoolPlugins = rootDir.resolve("bundle-pool/plugins")
    Files.createDirectories(bundlePoolPlugins)
    Files.writeString(bundlePoolPlugins.resolve("org.eclipse.equinox.launcher_1.0.0.jar"), "")
    val repoDir = issueDir.resolve("repo")
    Files.createDirectories(repoDir.resolve(".git"))
    val bundleDir = repoDir.resolve("org.example.bundle")
    Files.createDirectories(bundleDir.resolve("src/eclipse"))
    Files.createDirectories(bundleDir.resolve("src-deprecated"))
    Files.writeString(bundleDir.resolve("build.properties"), "source.. = src-deprecated/, src/eclipse/\n")
    val configPath = issueDir.resolve("pde.yaml")
    Files.writeString(
      configPath,
      """
        target:
          bundlePool: ../bundle-pool
        bundles:
          - path: repo/org.example.bundle
      """.trimIndent()
    )

    IjInit.initIjProjectFromConfig(configPath, issueDir)

    val projectDir = issueDir.resolve("ij-project")
    val eclipsePartial = Files.readString(projectDir.resolve(".idea/eclipse-partial.xml"))
    assertTrue(eclipsePartial.contains("location=\"\$PROJECT_DIR\$/../.target/p2/org.eclipse.equinox.p2.engine/profileRegistry/profile.Profile\""))
    assertTrue(eclipsePartial.contains("launcherJar=\"\$PROJECT_DIR\$/../../bundle-pool/plugins/org.eclipse.equinox.launcher_1.0.0.jar\""))

    val formatter = Files.readString(projectDir.resolve(".idea/eclipseCodeFormatter.xml"))
    assertTrue(formatter.contains("pathToConfigFileJava\" value=\"\$PROJECT_DIR\$/../../org.eclipse.jdt.core.prefs\""))
    assertTrue(!formatter.contains("\\\""))

    assertEquals(2, Regex("launcherJar=").findAll(eclipsePartial).count())

    val vcs = Files.readString(projectDir.resolve(".idea/vcs.xml"))
    assertTrue(!vcs.contains("directory=\"\$PROJECT_DIR\$\""))
    assertTrue(vcs.contains("directory=\"\$PROJECT_DIR\$/../repo\""))

    val module = Files.readString(projectDir.resolve("ij-module-files/org.example.bundle.iml"))
    assertTrue(module.contains("sourceFolder url=\"file://\$MODULE_DIR\$/../../repo/org.example.bundle/src-deprecated\""))
    assertTrue(module.contains("sourceFolder url=\"file://\$MODULE_DIR\$/../../repo/org.example.bundle/src/eclipse\""))
  }

  private fun setupBundleFixture(
    tempPrefix: String,
    manifest: String,
    jarRelativePaths: List<String> = emptyList()
  ): java.nio.file.Path {
    val baseDir = Files.createTempDirectory(tempPrefix)
    Files.writeString(baseDir.resolve("issue.yaml"), "id: EX-9\n")
    val bundleDir = baseDir.resolve("repo").resolve("org.example.bundle")
    Files.createDirectories(bundleDir.resolve("src"))
    Files.createDirectories(bundleDir.resolve("META-INF"))
    Files.writeString(bundleDir.resolve("META-INF/MANIFEST.MF"), manifest)
    jarRelativePaths.forEach { rel ->
      val jarPath = bundleDir.resolve(rel)
      Files.createDirectories(jarPath.parent)
      Files.writeString(jarPath, "")
    }
    val configPath = baseDir.resolve("pde.yaml")
    Files.writeString(
      configPath,
      """
        bundles:
          - path: repo/org.example.bundle
      """.trimIndent()
    )
    IjInit.initIjProjectFromConfig(configPath)
    return baseDir.resolve("ij-project/ij-module-files/org.example.bundle.iml")
  }

  @Test
  fun `Bundle-ClassPath jars emit one exported module library`() {
    val manifest = """
      Manifest-Version: 1.0
      Bundle-ManifestVersion: 2
      Bundle-SymbolicName: org.example.bundle
      Bundle-Version: 1.0.0
      Bundle-ClassPath: .,
       lib/foo.jar,
       lib/bar.jar
    """.trimIndent() + "\n"
    val moduleFile = setupBundleFixture(
      "ij-init-cp-jars",
      manifest,
      listOf("lib/foo.jar", "lib/bar.jar")
    )
    val contents = Files.readString(moduleFile)
    // One library named as pde's IntelliJ plugin names it, so that the plugin replaces it on resolve.
    assertEquals(1, Regex("<orderEntry type=\"module-library\" exported=\"\">").findAll(contents).count())
    assertTrue(contents.contains("<library name=\"PDE Runtime\">"), contents)
    assertEquals(2, Regex("<root url=\"jar://").findAll(contents).count())
    assertTrue(contents.contains("lib/foo.jar!/"))
    assertTrue(contents.contains("lib/bar.jar!/"))
  }

  @Test
  fun `bundle without Bundle-ClassPath header emits no module-library orderEntry`() {
    val manifest = """
      Manifest-Version: 1.0
      Bundle-ManifestVersion: 2
      Bundle-SymbolicName: org.example.bundle
      Bundle-Version: 1.0.0
    """.trimIndent() + "\n"
    val moduleFile = setupBundleFixture("ij-init-no-cp", manifest)
    val contents = Files.readString(moduleFile)
    assertTrue(!contents.contains("module-library"))
  }

  @Test
  fun `bundle with only dot Bundle-ClassPath emits no module-library orderEntry`() {
    val manifest = """
      Manifest-Version: 1.0
      Bundle-ManifestVersion: 2
      Bundle-SymbolicName: org.example.bundle
      Bundle-Version: 1.0.0
      Bundle-ClassPath: .
    """.trimIndent() + "\n"
    val moduleFile = setupBundleFixture("ij-init-cp-dot", manifest)
    val contents = Files.readString(moduleFile)
    assertTrue(!contents.contains("module-library"))
  }

  @Test
  fun `missing Bundle-ClassPath jar file emits no module-library orderEntry`() {
    val manifest = """
      Manifest-Version: 1.0
      Bundle-ManifestVersion: 2
      Bundle-SymbolicName: org.example.bundle
      Bundle-Version: 1.0.0
      Bundle-ClassPath: lib/missing.jar
    """.trimIndent() + "\n"
    val moduleFile = setupBundleFixture("ij-init-cp-missing", manifest)
    val contents = Files.readString(moduleFile)
    assertTrue(!contents.contains("module-library"))
  }

  /**
   * An issue dir with a target (framework, a jar bundle with a source bundle, a directory bundle with classes,
   * a nested jar and an asset-only class folder, an asset-only directory bundle with a source bundle) and two
   * workspace bundles: a host requiring the target bundles and shipping lib/own.jar, and a test fragment of the host
   * requiring a test library.
   */
  private class StaticClasspathFixture {
    val issueDir: Path = Files.createTempDirectory("ij-init-static")
    val configPath: Path = issueDir.resolve("pde.yaml")
    val plugins: Path = issueDir.resolve(".target/p2/bundle-pool/plugins")
    val projectDir: Path get() = issueDir.resolve("ij-project")

    init {
      Files.writeString(issueDir.resolve("issue.yaml"), "id: EX-9\n")
      val pool = plugins.parent
      Files.createDirectories(plugins)
      val registry = issueDir.resolve(".target/p2/org.eclipse.equinox.p2.engine/profileRegistry/profile.Profile")
      Files.createDirectories(registry)
      Files.writeString(
        registry.resolve("1.profile"),
        """
          <?xml version="1.0" encoding="UTF-8"?>
          <profile id="profile" timestamp="1" version="1.0.0">
            <properties>
              <property name="org.eclipse.equinox.p2.cache" value="${pool.toUri()}"/>
            </properties>
            <artifacts>
              <artifact classifier="osgi.bundle" id="org.eclipse.osgi" version="1.0.0"/>
              <artifact classifier="osgi.bundle" id="org.example.lib" version="1.0.0"/>
              <artifact classifier="osgi.bundle" id="org.example.lib.source" version="1.0.0"/>
              <artifact classifier="osgi.bundle" id="org.example.dir" version="2.0.0"/>
              <artifact classifier="osgi.bundle" id="org.example.assets" version="1.0.0"/>
              <artifact classifier="osgi.bundle" id="org.example.assets.source" version="1.0.0"/>
              <artifact classifier="osgi.bundle" id="org.example.testlib" version="1.0.0"/>
            </artifacts>
          </profile>
        """.trimIndent()
      )
      bundleJar("org.eclipse.osgi_1.0.0.jar", "org.eclipse.osgi", "1.0.0")
      bundleJar("org.example.lib_1.0.0.jar", "org.example.lib", "1.0.0", "Export-Package" to "org.example.lib")
      bundleJar("org.example.testlib_1.0.0.jar", "org.example.testlib", "1.0.0")
      bundleJar(
        "org.example.lib.source_1.0.0.jar", "org.example.lib.source", "1.0.0",
        "Eclipse-SourceBundle" to "org.example.lib;version=\"1.0.0\""
      )
      val dirBundle = plugins.resolve("org.example.dir_2.0.0")
      Files.createDirectories(dirBundle.resolve("META-INF"))
      Files.createDirectories(dirBundle.resolve("lib"))
      Files.writeString(dirBundle.resolve("lib/inner.jar"), "")
      Files.createDirectories(dirBundle.resolve("org/example/dir"))
      Files.writeString(dirBundle.resolve("org/example/dir/Dir.class"), "")
      Files.createDirectories(dirBundle.resolve("web"))
      Files.writeString(dirBundle.resolve("web/style.css"), "")
      Files.writeString(
        dirBundle.resolve("META-INF/MANIFEST.MF"),
        manifest("org.example.dir", "2.0.0", "Bundle-ClassPath: ., lib/inner.jar, web/", "Export-Package: org.example.dir")
      )
      val assetsBundle = plugins.resolve("org.example.assets_1.0.0")
      Files.createDirectories(assetsBundle.resolve("META-INF"))
      Files.createDirectories(assetsBundle.resolve("js"))
      Files.writeString(assetsBundle.resolve("js/app.js"), "")
      Files.writeString(assetsBundle.resolve("META-INF/MANIFEST.MF"), manifest("org.example.assets", "1.0.0"))
      bundleJar(
        "org.example.assets.source_1.0.0.jar", "org.example.assets.source", "1.0.0",
        "Eclipse-SourceBundle" to "org.example.assets;version=\"1.0.0\""
      )

      workspaceBundle(
        "org.example.host",
        manifest(
          "org.example.host", "1.0.0",
          "Bundle-ClassPath: ., lib/own.jar",
          "Require-Bundle: org.example.lib, org.example.dir, org.example.assets",
          "Export-Package: org.example.host"
        )
      )
      Files.createDirectories(issueDir.resolve("repo/org.example.host/lib"))
      Files.writeString(issueDir.resolve("repo/org.example.host/lib/own.jar"), "")
      workspaceBundle(
        "org.example.host.tests",
        manifest("org.example.host.tests", "1.0.0", "Fragment-Host: org.example.host", "Require-Bundle: org.example.testlib")
      )
      Files.writeString(
        configPath,
        """
          target:
            profileId: profile
            p2Path: .target/p2
          bundles:
            - path: repo/org.example.host
            - path: repo/org.example.host.tests
        """.trimIndent()
      )
    }

    val hostDir: Path get() = issueDir.resolve("repo/org.example.host")

    fun module(name: String): String = Files.readString(projectDir.resolve("ij-module-files/$name.iml"))

    fun library(fileName: String): String = Files.readString(projectDir.resolve(".idea/libraries/$fileName.xml"))

    private fun workspaceBundle(name: String, manifest: String) {
      val dir = issueDir.resolve("repo").resolve(name)
      Files.createDirectories(dir.resolve("src"))
      Files.createDirectories(dir.resolve("META-INF"))
      Files.writeString(dir.resolve("META-INF/MANIFEST.MF"), manifest)
      Files.writeString(dir.resolve("build.properties"), "source.. = src/\n")
    }

    private fun bundleJar(fileName: String, bsn: String, version: String, vararg headers: Pair<String, String>) {
      val mf = Manifest().apply {
        mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
        mainAttributes.putValue("Bundle-ManifestVersion", "2")
        mainAttributes.putValue("Bundle-SymbolicName", bsn)
        mainAttributes.putValue("Bundle-Version", version)
        headers.forEach { (key, value) -> mainAttributes.putValue(key, value) }
      }
      JarOutputStream(Files.newOutputStream(plugins.resolve(fileName)), mf).use { }
    }

    private fun manifest(bsn: String, version: String, vararg headers: String): String =
      (listOf("Manifest-Version: 1.0", "Bundle-ManifestVersion: 2", "Bundle-SymbolicName: $bsn", "Bundle-Version: $version") +
        headers).joinToString("\n", postfix = "\n")
  }

  @Test
  fun `static classpath adds workspace dependencies as module order entries`() {
    val fixture = StaticClasspathFixture()

    IjInit.initIjProjectFromConfig(fixture.configPath, fixture.issueDir, staticClasspath = true)

    val tests = fixture.module("org.example.host.tests")
    assertTrue(tests.contains("<orderEntry type=\"module\" module-name=\"org.example.host\" />"), tests)
    // The host's attached test fragment stays out of its dependencies, so the modules form no cycle.
    val host = fixture.module("org.example.host")
    assertTrue(!host.contains("type=\"module\""), host)
  }

  @Test
  fun `static classpath writes target bundles as project libraries in classpath order`() {
    val fixture = StaticClasspathFixture()

    IjInit.initIjProjectFromConfig(fixture.configPath, fixture.issueDir, staticClasspath = true)

    val host = fixture.module("org.example.host")
    val orderEntries = Regex("<orderEntry type=\"([a-zA-Z-]+)\"(?: name=\"([^\"]+)\")?").findAll(host)
      .map { match -> match.groupValues[2].ifEmpty { match.groupValues[1] } }
      .toList()
    assertEquals(
      listOf("inheritedJdk", "sourceFolder", "module-library", "PDE: org.example.lib@1.0.0", "PDE: org.example.dir@2.0.0"),
      orderEntries
    )
    assertTrue(host.contains("<orderEntry type=\"library\" name=\"PDE: org.example.lib@1.0.0\" level=\"project\" />"), host)
    // A module's own jars are exported, so modules depending on it see them as pde compile does.
    assertTrue(host.contains("<orderEntry type=\"module-library\" exported=\"\">"), host)
    assertTrue(host.contains("<library name=\"PDE Runtime\">"), host)
    assertTrue(host.contains("lib/own.jar!/"), host)
    assertTrue(!host.contains("org.eclipse.osgi"), host)

    val jarLibrary = fixture.library("PDE__org_example_lib_1_0_0")
    assertTrue(jarLibrary.contains("<library name=\"PDE: org.example.lib@1.0.0\">"), jarLibrary)
    assertTrue(
      jarLibrary.contains("<root url=\"jar://\$PROJECT_DIR\$/../.target/p2/bundle-pool/plugins/org.example.lib_1.0.0.jar!/\" />"),
      jarLibrary
    )
    val dirLibrary = fixture.library("PDE__org_example_dir_2_0_0")
    assertTrue(dirLibrary.contains("<root url=\"file://\$PROJECT_DIR\$/../.target/p2/bundle-pool/plugins/org.example.dir_2.0.0\" />"), dirLibrary)
    assertTrue(dirLibrary.contains("<root url=\"jar://\$PROJECT_DIR\$/../.target/p2/bundle-pool/plugins/org.example.dir_2.0.0/lib/inner.jar!/\" />"), dirLibrary)

    // The fragment compiles against its host's closure, so it shares the host's libraries.
    val tests = fixture.module("org.example.host.tests")
    assertTrue(tests.contains("name=\"PDE: org.example.lib@1.0.0\" level=\"project\""), tests)
  }

  @Test
  fun `static classpath leaves out target directory roots without class files`() {
    val fixture = StaticClasspathFixture()

    IjInit.initIjProjectFromConfig(fixture.configPath, fixture.issueDir, staticClasspath = true)

    // The bundle root with a class file and the nested jar stay; the asset-only class folder goes.
    val dirLibrary = fixture.library("PDE__org_example_dir_2_0_0")
    val classes = dirLibrary.substringAfter("<CLASSES>").substringBefore("</CLASSES>")
    assertTrue(classes.contains("org.example.dir_2.0.0\" />"), dirLibrary)
    assertTrue(classes.contains("org.example.dir_2.0.0/lib/inner.jar!/"), dirLibrary)
    assertTrue(!classes.contains("web"), dirLibrary)
    assertTrue(fixture.library("PDE__org_example_lib_1_0_0").contains("org.example.lib_1.0.0.jar!/"))

    // A bundle left with no class roots is neither written nor referenced, even though it has a source bundle.
    assertTrue(!Files.exists(fixture.projectDir.resolve(".idea/libraries/PDE__org_example_assets_1_0_0.xml")))
    val host = fixture.module("org.example.host")
    assertTrue(!host.contains("org.example.assets"), host)
  }

  @Test
  fun `static classpath attaches source bundles from the target`() {
    val fixture = StaticClasspathFixture()

    IjInit.initIjProjectFromConfig(fixture.configPath, fixture.issueDir, staticClasspath = true)

    val jarLibrary = fixture.library("PDE__org_example_lib_1_0_0")
    val sources = jarLibrary.substringAfter("<SOURCES>").substringBefore("</SOURCES>")
    assertTrue(sources.contains("org.example.lib.source_1.0.0.jar!/"), jarLibrary)
    val dirLibrary = fixture.library("PDE__org_example_dir_2_0_0")
    assertTrue(dirLibrary.contains("<SOURCES />"), dirLibrary)
  }

  @Test
  fun `static classpath removes the project libraries it wrote before and no module uses any more`() {
    val fixture = StaticClasspathFixture()
    IjInit.initIjProjectFromConfig(fixture.configPath, fixture.issueDir, staticClasspath = true)
    val librariesDir = fixture.projectDir.resolve(".idea/libraries")
    val stale = librariesDir.resolve("org_example_gone_1_0_0.xml")
    Files.writeString(stale, Files.readString(librariesDir.resolve("PDE__org_example_lib_1_0_0.xml")))
    val own = librariesDir.resolve("mine.xml")
    Files.writeString(own, "<component name=\"libraryTable\"><library name=\"mine\" /></component>\n")

    IjInit.initIjProjectFromConfig(fixture.configPath, fixture.issueDir, staticClasspath = true)

    assertTrue(!Files.exists(stale))
    assertTrue(Files.exists(own))
    assertTrue(Files.exists(librariesDir.resolve("PDE__org_example_lib_1_0_0.xml")))
  }

  @Test
  fun `static classpath gives a fragment its own dependencies but not its host`() {
    val fixture = StaticClasspathFixture()

    IjInit.initIjProjectFromConfig(fixture.configPath, fixture.issueDir, staticClasspath = true)

    // As in Eclipse PDE, a host doesn't see what its test fragment requires; pde compile still attaches it.
    assertTrue(fixture.module("org.example.host.tests").contains("name=\"PDE: org.example.testlib@1.0.0\""))
    assertTrue(!fixture.module("org.example.host").contains("org.example.testlib"))
  }

  @Test
  fun `static classpath writes jars extra classpath as a module library of the bundle alone`() {
    val fixture = StaticClasspathFixture()
    Files.writeString(
      fixture.hostDir.resolve("build.properties"),
      "source.. = src/\njars.extra.classpath = extra/compile.jar,platform:/plugin/org.example.lib\n"
    )
    Files.createDirectories(fixture.hostDir.resolve("extra"))
    Files.writeString(fixture.hostDir.resolve("extra/compile.jar"), "")

    IjInit.initIjProjectFromConfig(fixture.configPath, fixture.issueDir, staticClasspath = true)

    val host = fixture.module("org.example.host")
    val extra = host.substringAfter("<library name=\"PDE CompileOnly\">", "").substringBefore("</library>")
    assertTrue(extra.contains("extra/compile.jar!/"), host)
    assertTrue(extra.contains("org.example.lib_1.0.0.jar!/"), host)
    assertTrue(host.contains("<orderEntry type=\"module-library\">\n      <library name=\"PDE CompileOnly\">"), host)
    assertTrue(!fixture.module("org.example.host.tests").contains("PDE CompileOnly"))
  }

  @Test
  fun `without static classpath the module files hold only the bundle's own entries`() {
    val fixture = StaticClasspathFixture()

    IjInit.initIjProjectFromConfig(fixture.configPath, fixture.issueDir)

    assertTrue(!Files.exists(fixture.projectDir.resolve(".idea/libraries")))
    val host = fixture.module("org.example.host")
    assertTrue(host.contains("<orderEntry type=\"module-library\" exported=\"\">"), host)
    assertTrue(host.contains("<library name=\"PDE Runtime\">"), host)
    assertTrue(host.contains("lib/own.jar!/"), host)
    assertTrue(!host.contains("type=\"library\""), host)
    val tests = fixture.module("org.example.host.tests")
    assertTrue(!tests.contains("type=\"module\""), tests)
  }

  @Test
  fun `findConfigPath finds config in parent directory`() {
    val baseDir = Files.createTempDirectory("ij-init-find")
    val configPath = baseDir.resolve("pde.yaml")
    Files.writeString(configPath, "bundles: []\n")

    val nestedDir = baseDir.resolve("nested").resolve("child")
    Files.createDirectories(nestedDir)

    val resolved = IjInit.findConfigPath(nestedDir)
    assertNotNull(resolved)
    assertEquals(configPath.normalize().toString(), resolved.normalize().toString())
  }
}
