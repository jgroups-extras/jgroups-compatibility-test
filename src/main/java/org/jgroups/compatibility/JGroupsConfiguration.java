package org.jgroups.compatibility;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * The stack the nodes of a cluster run, with the values a test gives to the stack's placeholders.
 * <p>
 * A test names the stack it was written for, and a run chooses another one with {@value #STACK_PROPERTY}, so the same
 * test runs on every stack without changes.
 * </p>
 * <p>
 * Each property is set as a system property on the JVM of every node, where JGroups resolves the stack's
 * {@code ${name:default}} placeholders. The test JVM's system properties are never changed.
 * </p>
 * <p>
 * Instances are immutable and safe to share between threads.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
public final class JGroupsConfiguration {

    public static final String STACK_PROPERTY = "jgroups.cluster.stack";
    public static final String DEFAULT_STACK = "stacks/tcp.xml";

    private final String stack;
    private final Map<String, String> properties;

    /**
     * Creates a configuration.
     *
     * @param stack      the stack file, as a classpath resource.
     * @param properties the system properties set on every node's JVM, copied.
     */
    private JGroupsConfiguration(String stack, Map<String, String> properties) {
        this.stack = stack;
        this.properties = properties;
    }

    /**
     * Returns a configuration on the stack named by {@value #STACK_PROPERTY}, or on the given stack when the property
     * is not set.
     * <p>
     * The stack is a classpath resource, resolved by each node in its own JVM. It must be valid for every version the
     * test starts nodes on.
     * </p>
     *
     * @param stack the stack the test was written for, e.g. {@code stacks/tcp.xml}.
     * @return a configuration without properties.
     */
    public static JGroupsConfiguration asDefault(String stack) {
        Objects.requireNonNull(stack, "stack");
        String selected = System.getProperty(STACK_PROPERTY);
        selected = selected == null || selected.isBlank() ? stack : selected;
        return new JGroupsConfiguration(selected, Map.of());
    }

    /**
     * Returns a configuration that also sets a system property on the JVM of every node.
     * <p>
     * This is how a test gives a value to a placeholder of the stack, e.g. {@code jgroups.fd_all3.timeout}. Setting
     * the same name again replaces its value. This configuration is left unchanged.
     * </p>
     *
     * @param name  the property name.
     * @param value the property value.
     * @return a new configuration with the property.
     */
    public JGroupsConfiguration property(String name, String value) {
        Map<String, String> copy = new HashMap<>(properties);
        copy.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(value, "value"));
        return new JGroupsConfiguration(stack, Collections.unmodifiableMap(copy));
    }

    /**
     * Returns the stack every node runs.
     *
     * @return the stack file, as a classpath resource.
     */
    public String stack() {
        return stack;
    }

    /**
     * Returns the system properties set on every node's JVM.
     *
     * @return an immutable map of property names to values.
     */
    Map<String, String> properties() {
        return Collections.unmodifiableMap(properties);
    }

}
