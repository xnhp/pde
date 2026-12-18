package cn.varsa.pde.resolver.cli

import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.Attributes
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import java.util.zip.ZipEntry

/**
 * Writes a small simple p2 repository (content.xml, artifacts.xml, plugins/) with empty OSGi bundles, for tests
 * that run the p2 installer without network access. A bundle with `unpacked = true` carries p2's `zipped`
 * touchpoint instruction, so p2 installs it as a directory, like com.sun.jna in the real runtime.
 */
object LocalP2Repository {
  data class Bundle(val bsn: String, val version: String, val unpacked: Boolean = false) {
    /** The name p2 gives it in a bundle pool, as in runtime-bundles.lock. */
    val poolName: String get() = if (unpacked) "${bsn}_$version" else "${bsn}_$version.jar"
  }

  fun write(dir: Path, bundles: List<Bundle>): Path {
    val plugins = Files.createDirectories(dir.resolve("plugins"))
    bundles.forEach { Files.write(plugins.resolve("${it.bsn}_${it.version}.jar"), bundleJar(it.bsn, it.version)) }
    Files.writeString(dir.resolve("content.xml"), contentXml(bundles))
    Files.writeString(dir.resolve("artifacts.xml"), artifactsXml(dir, bundles))
    return dir
  }

  fun bundleJar(bsn: String, version: String, lazy: Boolean = false): ByteArray {
    val manifest = Manifest().apply {
      mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
      mainAttributes.putValue("Bundle-ManifestVersion", "2")
      mainAttributes.putValue("Bundle-SymbolicName", bsn)
      mainAttributes.putValue("Bundle-Version", version)
      if (lazy) mainAttributes.putValue("Bundle-ActivationPolicy", "lazy")
    }
    val bytes = ByteArrayOutputStream()
    JarOutputStream(bytes, manifest).use { jar ->
      jar.putNextEntry(ZipEntry("readme.txt"))
      jar.write("$bsn $version\n".toByteArray())
      jar.closeEntry()
    }
    return bytes.toByteArray()
  }

  private fun contentXml(bundles: List<Bundle>): String = buildString {
    appendLine("<?xml version='1.0' encoding='UTF-8'?>")
    appendLine("<?metadataRepository version='1.2.0'?>")
    appendLine("<repository name='test' type='org.eclipse.equinox.internal.p2.metadata.repository.LocalMetadataRepository' version='1'>")
    appendLine("  <properties size='1'><property name='p2.timestamp' value='1'/></properties>")
    appendLine("  <units size='${bundles.size}'>")
    bundles.forEach { b ->
      val instructions = buildList {
        add("<instruction key='manifest'>Bundle-SymbolicName: ${b.bsn}&#xA;Bundle-Version: ${b.version}&#xA;</instruction>")
        if (b.unpacked) add("<instruction key='zipped'>true</instruction>")
      }
      appendLine(
        """
        |    <unit id='${b.bsn}' version='${b.version}'>
        |      <provides size='2'>
        |        <provided namespace='org.eclipse.equinox.p2.iu' name='${b.bsn}' version='${b.version}'/>
        |        <provided namespace='osgi.bundle' name='${b.bsn}' version='${b.version}'/>
        |      </provides>
        |      <artifacts size='1'><artifact classifier='osgi.bundle' id='${b.bsn}' version='${b.version}'/></artifacts>
        |      <touchpoint id='org.eclipse.equinox.p2.osgi' version='1.0.0'/>
        |      <touchpointData size='1'><instructions size='${instructions.size}'>${instructions.joinToString("")}</instructions></touchpointData>
        |    </unit>
        """.trimMargin()
      )
    }
    appendLine("  </units>")
    appendLine("</repository>")
  }

  private fun artifactsXml(dir: Path, bundles: List<Bundle>): String = buildString {
    appendLine("<?xml version='1.0' encoding='UTF-8'?>")
    appendLine("<?artifactRepository version='1.1.0'?>")
    appendLine("<repository name='test' type='org.eclipse.equinox.p2.artifact.repository.simpleRepository' version='1'>")
    appendLine("  <properties size='2'><property name='p2.timestamp' value='1'/><property name='p2.compressed' value='false'/></properties>")
    appendLine("  <mappings size='1'>")
    appendLine("    <rule filter='(&amp; (classifier=osgi.bundle))' output='\${repoUrl}/plugins/\${id}_\${version}.jar'/>")
    appendLine("  </mappings>")
    appendLine("  <artifacts size='${bundles.size}'>")
    bundles.forEach { b ->
      val size = Files.size(dir.resolve("plugins/${b.bsn}_${b.version}.jar"))
      appendLine("    <artifact classifier='osgi.bundle' id='${b.bsn}' version='${b.version}'>")
      appendLine("      <properties size='2'><property name='artifact.size' value='$size'/><property name='download.size' value='$size'/></properties>")
      appendLine("    </artifact>")
    }
    appendLine("  </artifacts>")
    appendLine("</repository>")
  }
}
