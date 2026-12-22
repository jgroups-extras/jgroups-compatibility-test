package org.jgroups.compatibility;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Builds the cluster a compatibility test runs against.
 *
 * <p>
 * The builder describes the cluster: the stack every node uses, the JGroups version the nodes start on and how many
 * nodes there are. Nothing runs until {@link JGroupsClusterDriver#start()} is called on the result.
 * </p>
 *
 * <p>
 * The cluster is named after the class that calls {@link #build()}, so clusters of different test classes never
 * join each other, and the cluster name shows which test the nodes belong to.
 * </p>
 *
 * <pre>{@code
 * JGroupsClusterDriver cluster = JGroupsClusterBuilder.configuration(JGroupsConfiguration.asDefault("stacks/tcp.xml"))
 *         .version(JGroupsVersion.from())
 *         .size(3)
 *         .build();
 * }</pre>
 *
 * @author José Bolina
 * @since 1.0
 */
public final class JGroupsClusterBuilder {

    private final JGroupsConfiguration configuration;
    private final Map<String, String> properties = new HashMap<>();
    private JGroupsVersion version;
    private int size = 1;

    private JGroupsClusterBuilder(JGroupsConfiguration configuration) {
        this.configuration = configuration;
    }

    /**
     * Starts describing a cluster whose nodes run the given configuration.
     *
     * @param configuration the stack and its properties, e.g. {@code JGroupsConfiguration.asDefault("stacks/tcp.xml")}.
     * @return a new builder.
     */
    public static JGroupsClusterBuilder configuration(JGroupsConfiguration configuration) {
        return new JGroupsClusterBuilder(Objects.requireNonNull(configuration, "configuration"));
    }

    /**
     * Sets the JGroups version the nodes start on.
     * <p>
     * Defaults to {@link JGroupsVersion#to()}, read when {@link #build()} is called. Nodes added later with
     * {@link JGroupsClusterDriver#add} choose their own version.
     * </p>
     *
     * @param version the version of the initial nodes.
     * @return this builder.
     */
    public JGroupsClusterBuilder version(JGroupsVersion version) {
        this.version = Objects.requireNonNull(version, "version");
        return this;
    }

    /**
     * Sets how many nodes {@link JGroupsClusterDriver#start()} starts.
     * <p>
     * Defaults to 1.
     * </p>
     *
     * @param size the number of initial nodes.
     * @return this builder.
     * @throws IllegalArgumentException if {@code size} is less than 1.
     */
    public JGroupsClusterBuilder size(int size) {
        if (size < 1)
            throw new IllegalArgumentException("size must be at least 1, was " + size);
        this.size = size;
        return this;
    }

    /**
     * Sets a system property on the JVM of every node.
     * <p>
     * This is how a test passes values to the stack file, e.g. a protocol attribute written as {@code ${name}}.
     * </p>
     *
     * @param name  the property name.
     * @param value the property value.
     * @return this builder.
     */
    public JGroupsClusterBuilder property(String name, String value) {
        properties.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(value, "value"));
        return this;
    }

    /**
     * Creates the driver for the described cluster.
     * <p>
     * No node is started. The cluster takes its name from the class calling this method.
     * </p>
     *
     * @return the driver controlling the cluster.
     * @throws IllegalStateException if no version was set and {@link JGroupsVersion#to()} cannot resolve one.
     */
    public JGroupsClusterDriver build() {
        // The caller is the test class, which gives a name to the cluster.
        Class<?> caller = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).getCallerClass();
        JGroupsVersion initial = version == null ? JGroupsVersion.to() : version;
        properties.putAll(configuration.properties());
        JGroupsClusterConfiguration jcc = new JGroupsClusterConfiguration(caller.getName(), configuration.stack(), initial, size, properties);
        return new ForkedClusterDriver(jcc);
    }
}
