package org.jgroups.compatibility;

import java.util.Map;

/**
 * The immutable description of a cluster, produced by {@link JGroupsClusterBuilder}.
 *
 * @param name       the cluster name, taken from the test class.
 * @param stack      the stack file every node uses, as a classpath resource.
 * @param version    the version of the initial nodes.
 * @param size       the number of initial nodes.
 * @param properties system properties set on every node's JVM.
 * @author José Bolina
 * @since 1.0
 */
record JGroupsClusterConfiguration(
        String name,
        String stack,
        JGroupsVersion version,
        int size,
        Map<String, String> properties
) {
    JGroupsClusterConfiguration {
        properties = Map.copyOf(properties);
    }
}
