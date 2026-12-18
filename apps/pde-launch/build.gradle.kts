plugins {
  alias(libs.plugins.kotlin)
  application
}

evaluationDependsOn(":target-installer")
evaluationDependsOn(":pde-runtime")

repositories {
  mavenCentral()
}

dependencies {
  implementation(kotlin("stdlib"))
  implementation("info.picocli:picocli:4.7.6")
  implementation("org.jetbrains.kotlinx:kotlinx-cli:0.3.6")
  implementation("org.yaml:snakeyaml:2.6")
  implementation("cn.varsa:cli-core:0.1.0-SNAPSHOT")
  implementation("io.modelcontextprotocol:kotlin-sdk-server:0.13.0")
  implementation(project(":remote-test-runner"))
  implementation(project(":pde-remote-test-runtime"))
  implementation(project(":pde-resolver"))
  implementation(project(":pde-launch-engine"))
  implementation(project(":pde-format"))
  runtimeOnly("org.slf4j:slf4j-simple:2.0.17")
  testImplementation(kotlin("test"))
}

application {
  mainClass = "cn.varsa.pde.launch.MainKt"
  applicationName = "pde"
}

tasks.test {
  // Tests assert on plain help text. Without this, picocli enables ANSI styling whenever it
  // detects a pseudo-TTY (e.g. TERM=xterm leaking into the test JVM from a Git Bash-launched
  // Gradle on Windows), and escape sequences inside "Usage: ..." break contains() assertions.
  systemProperty("picocli.ansi", "false")
}

distributions {
  main {
    contents {
      val targetInstallerProject = project(":target-installer")
      from(targetInstallerProject.layout.buildDirectory.file("libs/target-installer-launcher.jar")) {
        into("lib")
      }
      // pde's own app bundle of the optional commands' Eclipse runtime. `pde runtimes install` copies it
      // into the runtime next to the Eclipse bundles it installs from Eclipse's p2 repository (see
      // PdeRuntime); it has to come from the same build as the CLI, so it ships here.
      from(project(":pde-runtime").tasks.named("appBundleJar")) {
        into("lib/pde-runtime")
      }
    }
  }
}

listOf("assembleDist", "distTar", "distZip", "installDist").forEach { taskName ->
  tasks.named(taskName) {
    dependsOn(":target-installer:targetInstallerLauncherJar")
  }
}

tasks.register("verifyPdeRuntimeAppBundleInDist") {
  dependsOn(tasks.named("installDist"))
  val appBundleDir = layout.buildDirectory.dir("install/pde/lib/pde-runtime")
  inputs.dir(appBundleDir)
  doLast {
    val jars = appBundleDir.get().asFile.listFiles { f -> f.name.startsWith("cn.varsa.pde") && f.name.endsWith(".jar") }.orEmpty()
    if (jars.size != 1) {
      throw org.gradle.api.GradleException("pde distribution must contain exactly one lib/pde-runtime/cn.varsa.pde*.jar, found ${jars.size}")
    }
  }
}

tasks.register("verifyTargetInstallerLauncherInDist") {
  dependsOn(tasks.named("installDist"))
  val launcherJar = layout.buildDirectory.file("install/pde/lib/target-installer-launcher.jar")
  inputs.file(launcherJar)
  doLast {
    if (!launcherJar.get().asFile.isFile) {
      throw org.gradle.api.GradleException("pde distribution is missing lib/target-installer-launcher.jar")
    }
  }
}

val mcpStartScript = layout.buildDirectory.file("mcp/pde-mcp")

tasks.register("mcpStartScripts") {
  notCompatibleWithConfigurationCache("Generates a local absolute-classpath launcher script.")
  dependsOn(tasks.named("jar"))
  inputs.files(tasks.named<Jar>("jar"), configurations.runtimeClasspath)
  outputs.file(mcpStartScript)
  doLast {
    val classpath = (files(tasks.named<Jar>("jar")) + configurations.runtimeClasspath.get())
      .joinToString(":") { it.absolutePath }
    val script = mcpStartScript.get().asFile
    script.parentFile.mkdirs()
    script.writeText(
      """#!/usr/bin/env sh
exec java -cp '$classpath' cn.varsa.pde.launch.PdeMcpServerKt "$@"
"""
    )
    script.setExecutable(true)
  }
}

// toolchain/version configured in the root build
