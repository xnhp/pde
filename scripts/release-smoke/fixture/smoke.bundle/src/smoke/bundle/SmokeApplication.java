package smoke.bundle;

import org.eclipse.equinox.app.IApplication;
import org.eclipse.equinox.app.IApplicationContext;

/** Prints a marker line that release-smoke-test.sh looks for, then exits. */
public final class SmokeApplication implements IApplication {

    @Override
    public Object start(final IApplicationContext context) {
        System.out.println("SMOKE-APP: " + Greeter.greet("pde"));
        return IApplication.EXIT_OK;
    }

    @Override
    public void stop() {
        // nothing to stop
    }
}
