package cn.varsa.pde.resolver.cli

import java.nio.file.Path

/**
 * Wording for a command that can't run because another command has to run first. Such a command
 * fails with a non-zero exit code, and its message ends with [runFirst] naming the command that fixes it.
 */
object Prerequisites {
  /** The closing sentence of a prerequisite failure, e.g. `Run 'pde target install' first.` */
  fun runFirst(command: String): String = "Run '$command' first."

  /** No pde.yaml (or legacy launch config) was given or discovered; [configOption] when the command takes `--config`. */
  fun noLaunchConfig(configOption: Boolean = true): String {
    val found = "No launch config found (pde.yaml/launch.yaml/pde-launch.yaml)."
    val runInitConfig = runFirst("pde init-config")
    return if (configOption) "$found Pass --config, or ${runInitConfig.replaceFirstChar { it.lowercase() }}" else "$found $runInitConfig"
  }

  /** The target platform profile at [profilePath] has not been installed. */
  fun targetNotInstalled(profilePath: Path): String =
    "target profile registry does not exist: $profilePath (check target.profileId/target.p2Path). ${runFirst("pde target install")}"

  /** The bundle pool at [bundlePool] has not been provisioned. */
  fun bundlePoolMissing(bundlePool: Path): String =
    "Bundle pool does not exist: ${bundlePool.toAbsolutePath().normalize()} (check target.bundlePool). ${runFirst("pde target install")}"
}
