package cn.varsa.idea.pde.partial.plugin.resolver

/**
 * The order of a module's entries after a resolve: the JDK and the module's own sources ([isLeading]) where they
 * are, then the Kotlin runtime entries ([isKotlin]), then the entries the project model manages in the model's
 * order ([managedOrder], matched by [keyOf]), then all others in their order.
 */
internal fun <T> arrangeOrderEntries(
  entries: List<T>,
  managedOrder: List<String>,
  keyOf: (T) -> String?,
  isLeading: (T) -> Boolean,
  isKotlin: (T) -> Boolean
): List<T> {
  val leading = entries.filter(isLeading)
  val kotlin = entries.filter { !isLeading(it) && isKotlin(it) }
  val rest = entries.filter { !isLeading(it) && !isKotlin(it) }
  val byKey = rest.mapNotNull { entry -> keyOf(entry)?.let { it to entry } }.toMap()
  val managed = managedOrder.distinct().mapNotNull(byKey::get)
  return leading + kotlin + managed + (rest - managed.toSet())
}

/** The key of a module dependency in [arrangeOrderEntries]. */
internal fun moduleKey(moduleName: String): String = "module:$moduleName"

/** The key of a library entry in [arrangeOrderEntries]. */
internal fun libraryKey(libraryName: String): String = "library:$libraryName"
