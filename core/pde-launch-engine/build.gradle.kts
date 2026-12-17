plugins {
  alias(libs.plugins.kotlin)
}

repositories {
  mavenCentral()
}

dependencies {
  implementation(kotlin("stdlib"))
  implementation("cn.varsa:cli-core:0.1.0-SNAPSHOT")
  implementation(project(":pde-resolver"))
  implementation(project(":remote-test-runner"))
  implementation(project(":pde-remote-test-runtime"))
  implementation("org.jetbrains.kotlinx:kotlinx-cli:0.3.6")
  implementation("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml:2.17.1")
  implementation("com.fasterxml.jackson.module:jackson-module-kotlin:2.17.1")
  runtimeOnly("org.slf4j:slf4j-simple:2.0.16")
  testImplementation(kotlin("test"))
}

// toolchain/version configured in the root build

// The GitHub repository whose releases `pde runtimes install` downloads the runtime from
// (releases/download/cli/v<version>/pde-runtime-<version>.zip). The Release workflow passes
// -PpdeReleaseRepository=${{ github.repository }}; local builds default to knime-sandbox/pde.
val pdeReleaseRepository = providers.gradleProperty("pdeReleaseRepository")
  .map { it.trim() }
  .filter { it.isNotEmpty() }
  .orElse("knime-sandbox/pde")
val releaseInfoDir = layout.buildDirectory.dir("generated/pde-release")

val writePdeReleaseProperties by tasks.registering {
  description = "Write pde-release.properties (the GitHub repository the runtime is downloaded from)"
  val repository = pdeReleaseRepository
  val outputDir = releaseInfoDir
  inputs.property("repository", repository)
  outputs.dir(outputDir)
  doLast {
    val file = outputDir.get().file("cn/varsa/pde/resolver/cli/pde-release.properties").asFile
    file.parentFile.mkdirs()
    file.writeText("# Written by the build; see pdeReleaseRepository in core/pde-launch-engine/build.gradle.kts.\nrepository=${repository.get()}\n")
  }
}

sourceSets.main {
  resources.srcDir(writePdeReleaseProperties)
}

// PdeRuntimeTest checks that the stamped repository is the one this build was given.
tasks.test {
  val repository = pdeReleaseRepository
  inputs.property("pdeReleaseRepository", repository)
  doFirst { systemProperty("pde.test.releaseRepository", repository.get()) }
}
