import eclipsep2.skipEclipseRuntimes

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

// `pde runtimes install` installs exactly the Eclipse bundles pinned for the shared runtime; ship the
// lock file as a resource next to PdeRuntime (see PdeRuntime.PINS_RESOURCE).
val runtimePinsDir = layout.buildDirectory.dir("generated/pde-runtime-pins")
val copyRuntimePins by tasks.registering(Copy::class) {
  description = "Copy tools/pde-runtime/runtime-bundles.lock into the resources (pde-runtime-bundles.lock)"
  from(rootProject.layout.projectDirectory.file("tools/pde-runtime/runtime-bundles.lock"))
  rename { "pde-runtime-bundles.lock" }
  into(runtimePinsDir.map { it.dir("cn/varsa/pde/resolver/cli") })
}

sourceSets.main {
  resources.srcDir(files(runtimePinsDir).builtBy(copyRuntimePins))
}

tasks.test {
  // PdeRuntimeTest checks that PdeRuntime.DEFAULT_REPOSITORY is the repository the pins come from, and
  // that the shipped pins are the lock file's.
  val p2Repositories = providers.gradleProperty("p2Repositories").orElse("")
  inputs.property("p2Repositories", p2Repositories)
  systemProperty("pde.test.p2Repositories", p2Repositories.get())
  systemProperty("pde.test.runtimeBundlesLock", rootProject.file("tools/pde-runtime/runtime-bundles.lock").absolutePath)
}

// PdeRuntimeP2InstallTest runs the real p2 installer against p2 repositories it writes itself. The
// installer jar needs the Eclipse runtimes, so with -PskipEclipseRuntimes (ci.yml) those tests skip.
if (!skipEclipseRuntimes()) {
  val installerJar = project(":target-installer").layout.buildDirectory.file("libs/target-installer-launcher.jar")
  val installerCache = layout.buildDirectory.dir("tmp/target-installer-runtime")
  tasks.test {
    dependsOn(":target-installer:targetInstallerLauncherJar")
    inputs.file(installerJar)
    systemProperty("pde.test.targetInstaller", installerJar.get().asFile.absolutePath)
    systemProperty("pde.test.targetInstallerCache", installerCache.get().asFile.absolutePath)
  }
}
