plugins {
  alias(libs.plugins.kotlin)
}

// toolchain/version configured in the root build

repositories {
  mavenCentral()
}

// The code that runs as Eclipse applications inside the shared runtime (API analyzer, workspace
// setup, JDT build) lives in :pde-runtime, so this module and the CLI need none of the Eclipse
// platform libraries. What stays here is used in-process by the CLI and the IntelliJ plugin, plus
// the JSON contracts both sides of a runtime application share.
dependencies {
  // Root disables default stdlib; add explicitly
  implementation(kotlin("stdlib"))
  api("org.osgi:osgi.core:8.0.0")
  implementation("com.fasterxml.jackson.module:jackson-module-kotlin:2.17.1")
  // The standalone JDT batch compiler behind `pde compile` (EcjCompiler).
  implementation("org.eclipse.jdt:ecj:3.45.0")

  testImplementation(libs.junit)
  testImplementation(kotlin("test"))
}
