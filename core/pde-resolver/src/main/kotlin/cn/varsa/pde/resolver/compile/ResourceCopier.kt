package cn.varsa.pde.resolver.compile

import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.PathMatcher
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import kotlin.io.path.createDirectories

/**
 * Minimal PDE-like resource copy honoring bin.includes/bin.excludes globs.
 *
 * As in PDE Build, `.` in bin.includes names the bundle's own compiled-classes library, which the
 * compiler has already written to the output directory; it does not mean the bundle directory.
 * Only the subtrees an include can match are walked, and the output directory and Maven's
 * `target/` are never copied. Does not yet handle linked jars or source bundles.
 */
interface ResourceCopier {
  fun copy(
    root: Path,
    outDir: Path,
    includes: List<String>,
    excludes: List<String>,
    classpathEntries: List<String> = emptyList(),
    sourceRoots: List<String> = emptyList()
  )
}

object DefaultResourceCopier : ResourceCopier {
  /** Maven/Tycho build output in the bundle root; never a bundle resource. */
  private const val MAVEN_OUTPUT_DIR = "target"
  private val GLOB_CHARS = charArrayOf('*', '?', '[', '{', '\\')

  override fun copy(
    root: Path,
    outDir: Path,
    includes: List<String>,
    excludes: List<String>,
    classpathEntries: List<String>,
    sourceRoots: List<String>
  ) {
    val bundle = BundleLayout(root, outDir, buildMatchers(root, excludes))
    includes.forEach { copyInclude(bundle, it) }
    // Non-Java resources from source roots land at the top of the output directory.
    sourceRoots.map { Path.of(it).toAbsolutePath().normalize() }
      .filter { Files.isDirectory(it) }
      .forEach { copySourceRootResources(bundle, it) }
    classpathEntries.forEach { copyEmbeddedJar(bundle, it) }
  }

  private class BundleLayout(root: Path, val outDir: Path, private val excludeMatchers: List<PathMatcher>) {
    val root: Path = root.toAbsolutePath().normalize()
    val prunedDirs = setOf(outDir.toAbsolutePath().normalize(), this.root.resolve(MAVEN_OUTPUT_DIR))

    fun isExcluded(file: Path): Boolean {
      val rel = root.relativize(file)
      return excludeMatchers.any { it.matches(rel) }
    }
  }

  private fun copyInclude(bundle: BundleLayout, include: String) {
    val pattern = normalizeInclude(include) ?: return
    val start = bundle.root.resolve(literalPrefix(pattern)).normalize()
    if (!start.startsWith(bundle.root) || !Files.exists(start)) return
    // A literal entry naming a directory (`icons`) means the whole directory.
    val effective = if (pattern.none { it in GLOB_CHARS } && Files.isDirectory(start)) "$pattern/**" else pattern
    val includeMatchers = buildMatchers(bundle.root, listOf(effective))
    walkFiles(start, bundle.prunedDirs) { file ->
      val rel = bundle.root.relativize(file)
      if (includeMatchers.any { it.matches(rel) } && !bundle.isExcluded(file)) {
        copyFile(file, bundle.outDir.resolve(rel.toString()))
      }
    }
  }

  private fun copySourceRootResources(bundle: BundleLayout, srcRoot: Path) {
    walkFiles(srcRoot, bundle.prunedDirs) { file ->
      if (!file.startsWith(bundle.root) || !bundle.isExcluded(file)) {
        copyFile(file, bundle.outDir.resolve(srcRoot.relativize(file).toString()))
      }
    }
  }

  /** Copies an embedded Bundle-ClassPath entry that lives inside the bundle (e.g., lib/foo.jar). */
  private fun copyEmbeddedJar(bundle: BundleLayout, entry: String) {
    val path = Path.of(entry).toAbsolutePath().normalize()
    if (!path.startsWith(bundle.root) || bundle.prunedDirs.any { path.startsWith(it) }) return
    if (!Files.isRegularFile(path)) return
    val target = bundle.outDir.resolve(bundle.root.relativize(path).toString())
    if (!Files.exists(target)) copyFile(path, target)
  }

  /** The glob for one bin.includes entry, or null for `.` (the compiled-classes library). */
  private fun normalizeInclude(pattern: String): String? {
    val trimmed = pattern.trim().removePrefix("./")
    return when {
      trimmed.isEmpty() || trimmed == "." -> null
      trimmed.endsWith("/") -> "$trimmed**"
      else -> trimmed
    }
  }

  /** The leading path segments of [pattern] that contain no glob syntax: where a walk must start. */
  private fun literalPrefix(pattern: String): String =
    pattern.split('/').takeWhile { segment -> segment.none { it in GLOB_CHARS } }.joinToString("/")

  /** Visits the regular non-Java files under [start] (or [start] itself), skipping [prunedDirs]. */
  private fun walkFiles(start: Path, prunedDirs: Set<Path>, action: (Path) -> Unit) {
    if (prunedDirs.any { start.startsWith(it) }) return
    Files.walkFileTree(
      start,
      object : SimpleFileVisitor<Path>() {
        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult =
          if (dir in prunedDirs) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE

        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
          if (attrs.isRegularFile && !file.fileName.toString().endsWith(".java")) action(file)
          return FileVisitResult.CONTINUE
        }

        override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE
      }
    )
  }

  private fun copyFile(source: Path, target: Path) {
    target.parent?.createDirectories()
    Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING)
  }

  private fun buildMatchers(root: Path, patterns: List<String>): List<PathMatcher> =
    patterns.flatMap { pattern ->
      val normalized = if (pattern.endsWith("/")) "$pattern**" else pattern
      val alts = if (normalized.startsWith("**/")) listOf(normalized.removePrefix("**/")) else emptyList()
      listOf(normalized) + alts
    }.map { pat -> root.fileSystem.getPathMatcher("glob:$pat") }
}
