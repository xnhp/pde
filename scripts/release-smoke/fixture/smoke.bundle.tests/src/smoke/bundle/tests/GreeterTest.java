package smoke.bundle.tests;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import smoke.bundle.Greeter;

// Deliberately unformatted: release-smoke-test.sh expects `pde format check` to report it.
public class GreeterTest {
@Test public void greets(){assertEquals("Hello, pde",Greeter.greet("pde"));}
}
