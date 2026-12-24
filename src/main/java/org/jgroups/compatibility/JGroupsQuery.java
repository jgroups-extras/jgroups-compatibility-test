package org.jgroups.compatibility;

import javax.management.MBeanServerConnection;

/**
 * Reads the state of a node from the test JVM, over the node's JMX connection.
 *
 * <p>
 * Every node registers its channel and its protocols in JMX, so a query reads what JGroups exposes there, such as a
 * protocol's counters, without running anything inside the node. A query is never sent to the node, so unlike a
 * {@link JGroupsOperation} it needs no serialization. State that JMX does not expose needs an operation instead.
 * </p>
 *
 * <p>
 * A protocol is registered under {@code jgroups:type=protocol,cluster=<cluster>,protocol=<simple name>}, with the
 * cluster name quoted by {@link javax.management.ObjectName#quote(String)}. Its attributes carry the names the node's
 * own version of JGroups gives them, such as {@code xmit_reqs_sent}.
 * </p>
 *
 * @param <T> the type of the result.
 * @author José Bolina
 * @since 1.0
 */
@FunctionalInterface
public interface JGroupsQuery<T> {

    /**
     * The JMX domain every node registers its channel and protocols under.
     */
    String JMX_DOMAIN = "jgroups";

    /**
     * Reads the value from a node.
     *
     * @param connection the node's JMX connection.
     * @param cluster    the name of the cluster, unquoted, as the node registered it.
     * @return the value read.
     * @throws Exception if the value cannot be read; the caller of {@link JGroupsNodeDriver#query(JGroupsQuery)}
     *                   receives it as the cause of the failure.
     */
    T apply(MBeanServerConnection connection, String cluster) throws Exception;
}
