package cn.varsa.pde.resolver.compile

import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ResourceCopierTest {
  @Rule
  @JvmField
  val temp = TemporaryFolder()

  @Test
  fun `copies bin includes and respects excludes`() {
    val bundle = temp.newFolder("bundle").toPath()
    bundle.resolve("plugin.xml").writeText("<plugin/>")
    bundle.resolve("notes.md").writeText("skip me")
    val srcDir = bundle.resolve("src").createDirectories()
    srcDir.resolve("Example.java").writeText("class Example {}")

    val outDir = bundle.resolve("bin")
    DefaultResourceCopier.copy(
      root = bundle,
      outDir = outDir,
      includes = listOf(".", "plugin.xml", "notes.md"),
      excludes = listOf("**/*.md"),
      classpathEntries = emptyList(),
      sourceRoots = emptyList()
    )

    assertTrue(outDir.resolve("plugin.xml").toFile().exists(), "plugin.xml should be copied")
    assertFalse(outDir.resolve("notes.md").toFile().exists(), "excluded files should not be copied")
    assertFalse(outDir.resolve("src/Example.java").toFile().exists(), "java sources must not be copied")
  }

  @Test
  fun `copies embedded bundle classpath jars`() {
    val bundle = temp.newFolder("bundle2").toPath()
    val libDir = bundle.resolve("lib").createDirectories()
    val jarPath = libDir.resolve("embedded.jar")
    Files.write(jarPath, byteArrayOf(0x50, 0x4B, 0x03, 0x04)) // minimal zip header

    val outDir = bundle.resolve("bin")
    DefaultResourceCopier.copy(
      root = bundle,
      outDir = outDir,
      includes = listOf("."),
      excludes = emptyList(),
      classpathEntries = listOf(jarPath.toString()),
      sourceRoots = emptyList()
    )

    assertTrue(outDir.resolve("lib/embedded.jar").toFile().exists(), "embedded jar should be copied to output")
  }

  @Test
  fun `copies non-java resources from source roots`() {
    val bundle = temp.newFolder("bundle3").toPath()
    val srcDir = bundle.resolve("src/eclipse").createDirectories()
    srcDir.resolve("log4j/log4j-0.xml").apply {
      parent.createDirectories()
      writeText("<log4j/>")
    }
    srcDir.resolve("Example.java").writeText("class Example {}")

    val outDir = bundle.resolve("bin")
    DefaultResourceCopier.copy(
      root = bundle,
      outDir = outDir,
      includes = listOf("."),
      excludes = emptyList(),
      classpathEntries = emptyList(),
      sourceRoots = listOf(srcDir.toString())
    )

    assertTrue(outDir.resolve("log4j/log4j-0.xml").toFile().exists(), "resource from source root should be copied")
    assertFalse(outDir.resolve("Example.java").toFile().exists(), "java sources must not be copied")
  }

  @Test
  fun `dot names the compiled classes, not the bundle directory`() {
    val bundle = temp.newFolder("bundle4").toPath()
    bundle.resolve("META-INF").createDirectories().resolve("MANIFEST.MF").writeText("Manifest-Version: 1.0")
    bundle.resolve("plugin.xml").writeText("<plugin/>")
    bundle.resolve("pom.xml").writeText("<project/>")
    bundle.resolve("build.properties").writeText("bin.includes = .")
    bundle.resolve("src").createDirectories().resolve("notes.txt").writeText("not a source root")
    bundle.resolve("target/classes").createDirectories().resolve("Old.class").writeText("stale")

    val outDir = bundle.resolve("bin")
    DefaultResourceCopier.copy(
      root = bundle,
      outDir = outDir,
      includes = listOf(".", "META-INF/", "plugin.xml"),
      excludes = emptyList()
    )

    assertEquals(
      setOf("META-INF/MANIFEST.MF", "plugin.xml"),
      relativeFiles(outDir),
      "only the listed resources belong in the output; '.' is the compiled-classes library"
    )
  }

  @Test
  fun `wildcard includes never copy the output dir or maven target`() {
    val bundle = temp.newFolder("bundle5").toPath()
    bundle.resolve("nested").createDirectories().resolve("a.xml").writeText("<a/>")
    bundle.resolve("target").createDirectories().resolve("b.xml").writeText("<b/>")
    val outDir = bundle.resolve("bin").createDirectories()
    outDir.resolve("c.xml").writeText("<c/>")

    DefaultResourceCopier.copy(
      root = bundle,
      outDir = outDir,
      includes = listOf("**/*.xml"),
      excludes = emptyList()
    )

    assertEquals(setOf("c.xml", "nested/a.xml"), relativeFiles(outDir))
  }

  @Test
  fun `literal directory include copies the directory`() {
    val bundle = temp.newFolder("bundle6").toPath()
    bundle.resolve("icons/sub").createDirectories().resolve("a.png").writeText("png")
    bundle.resolve("icons/b.png").writeText("png")

    val outDir = bundle.resolve("bin")
    DefaultResourceCopier.copy(
      root = bundle,
      outDir = outDir,
      includes = listOf("icons"),
      excludes = listOf("icons/b.png")
    )

    assertEquals(setOf("icons/sub/a.png"), relativeFiles(outDir))
  }

  @Test
  fun `source root at the bundle root skips the output dir and maven target`() {
    val bundle = temp.newFolder("bundle7").toPath()
    bundle.resolve("Example.java").writeText("class Example {}")
    bundle.resolve("messages.properties").writeText("k=v")
    bundle.resolve("target").createDirectories().resolve("stale.properties").writeText("k=v")
    val outDir = bundle.resolve("bin").createDirectories()

    DefaultResourceCopier.copy(
      root = bundle,
      outDir = outDir,
      includes = listOf("."),
      excludes = emptyList(),
      sourceRoots = listOf(bundle.toString())
    )

    assertEquals(setOf("messages.properties"), relativeFiles(outDir))
  }

  private fun relativeFiles(dir: Path): Set<String> =
    Files.walk(dir).use { stream ->
      stream.filter { Files.isRegularFile(it) }
        .map { dir.relativize(it).toString().replace('\\', '/') }
        .toList()
        .toSet()
    }
}
