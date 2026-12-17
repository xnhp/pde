package pde.format

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DefaultFormatterProfileTest {
    @Test
    fun `default profile is packaged and holds formatter options`() {
        val options = ProfileParser.loadOptions(DefaultFormatterProfile.resolve())

        assertTrue(options.keys.any { it.startsWith("org.eclipse.jdt.core.formatter.") })
    }
}
