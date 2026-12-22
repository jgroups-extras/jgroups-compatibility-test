package org.jgroups.compatibility.internal.logging;

import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.config.plugins.Plugin;
import org.apache.logging.log4j.core.lookup.StrLookup;

/**
 * Resolves {@code ${testName:}} in log4j2.xml to the test class running, so each class logs next to its nodes' logs.
 * <p>
 * A single field, not a thread-local: test classes run one at a time, and the harness also logs from pooled and RMI
 * threads that a thread-local would not reach.
 * </p>
 */
@Plugin(name = "testName", category = StrLookup.CATEGORY)
public final class TestNameLookup implements StrLookup {

    private static final String NO_TEST = "general-execution";

    private static volatile String testName;

    /**
     * Names the test class running, for every log event from then on.
     * <p>
     * The name holds until the next call, from any thread.
     * </p>
     *
     * @param name the fully qualified name of the test class.
     */
    public static void set(String name) {
        testName = name;
    }

    @Override
    public String lookup(String key) {
        String name = testName;
        return name != null ? name : NO_TEST;
    }

    @Override
    public String lookup(LogEvent event, String key) {
        return lookup(key);
    }
}
