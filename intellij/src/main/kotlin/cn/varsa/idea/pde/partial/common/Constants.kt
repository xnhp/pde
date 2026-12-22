package cn.varsa.idea.pde.partial.common

import cn.varsa.pde.resolver.ij.IjLibraryNames

const val ManifestMf = "MANIFEST.MF"
const val MetaInf = "META-INF"
const val ManifestPath = "$MetaInf/$ManifestMf"
const val PluginsXml = "plugin.xml"
const val FragmentXml = "fragment.xml"
const val FeatureXml = "feature.xml"
const val BuildProperties = "build.properties"

const val Features = "features"
const val Dropins = "dropins"
const val Plugins = "plugins"
const val Artifacts = "artifacts"

const val PartialPrefix = "PDE: "
const val ArtifactPrefix = PartialPrefix
const val ModuleLibraryName = IjLibraryNames.BUNDLE_CLASSPATH
const val ModuleCompileOnlyLibraryName = IjLibraryNames.EXTRA_CLASSPATH
const val ProjectLibraryNamePrefix = IjLibraryNames.PROJECT_LIBRARY_PREFIX

const val KotlinBundleSymbolName = "org.jetbrains.kotlin.osgi-bundle"
const val KotlinOrderEntryName = "KotlinJavaRuntime"

const val Java = "java"
const val Kotlin = "kotlin"

const val SystemBundle = "system.bundle"
const val OrgEclipseOSGI = "org.eclipse.osgi"
