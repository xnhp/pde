package smoke.bundle;

/**
 * Greets.
 *
 * @since 1.0
 */
public final class Greeter {

    private Greeter() {
    }

    /**
     * @param name who to greet
     * @return the greeting
     */
    public static String greet(final String name) {
        return "Hello, " + name;
    }
}
