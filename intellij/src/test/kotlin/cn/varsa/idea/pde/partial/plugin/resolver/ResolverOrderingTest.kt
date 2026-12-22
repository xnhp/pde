package cn.varsa.idea.pde.partial.plugin.resolver

import org.junit.Assert.assertEquals
import org.junit.Test

class ResolverOrderingTest {
  private fun arrange(entries: List<String>, managed: List<String>) = arrangeOrderEntries(
    entries,
    managed,
    keyOf = { it.takeIf { name -> name.startsWith("module:") || name.startsWith("library:") } },
    isLeading = { it == "<jdk>" || it == "<source>" },
    isKotlin = { it.startsWith("library:KotlinJavaRuntime") }
  )

  @Test
  fun `leads with the JDK and sources, then Kotlin, then the model's entries in its order, then the rest`() {
    val entries = listOf(
      "library:PDE: b@1", "<jdk>", "user", "module:host", "library:KotlinJavaRuntime", "<source>", "library:PDE Runtime"
    )

    val arranged = arrange(entries, listOf("library:PDE Runtime", "module:host", "library:PDE: b@1"))

    assertEquals(
      listOf("<jdk>", "<source>", "library:KotlinJavaRuntime", "library:PDE Runtime", "module:host", "library:PDE: b@1", "user"),
      arranged
    )
  }

  @Test
  fun `model entries missing from the module are skipped`() {
    val arranged = arrange(listOf("<jdk>", "<source>", "module:a"), listOf("library:PDE Runtime", "module:a"))

    assertEquals(listOf("<jdk>", "<source>", "module:a"), arranged)
  }
}
