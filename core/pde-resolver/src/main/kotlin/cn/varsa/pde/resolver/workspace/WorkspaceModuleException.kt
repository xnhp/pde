package cn.varsa.pde.resolver.workspace

/**
 * Signals that a configured workspace module cannot be loaded (e.g., missing directory or manifest).
 */
open class WorkspaceModuleException(message: String) : RuntimeException(message)

/**
 * Signals that a workspace bundle with Java sources has no compiled classes yet, so it can't be launched.
 */
class MissingCompiledClassesException(message: String) : WorkspaceModuleException(message)
