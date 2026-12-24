package org.jgroups.compatibility;

/**
 * Controls a cluster of JGroups nodes, each running in its own JVM.
 * <p>
 * Nodes are identified by their index, starting at 0 in the order they were created. The initial nodes come from
 * {@link JGroupsClusterBuilder}; more can be added with {@link #add(JGroupsVersion)}. Indices never change, also when
 * a node is stopped.
 * </p>
 * <p>
 * The driver is shared by every test method that uses it. A method that adds, stops or kills nodes leaves the cluster
 * that way for the methods after it.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
public sealed interface JGroupsClusterDriver permits ForkedClusterDriver {

    /**
     * Starts every node in index order and returns once they form one cluster.
     * <p>
     * The node with index 0 starts first and becomes the coordinator.
     * </p>
     *
     * @throws IllegalStateException if a node cannot be started or does not join the cluster in time.
     */
    void start();

    /**
     * Stops every node.
     * <p>
     * Nodes are asked to leave the cluster; a node that does not exit in time is killed. It is safe to call after a
     * failed or partial {@link #start()}, and more than once. After it returns, no JVM started by this driver is
     * running.
     * </p>
     */
    void stop();

    /**
     * Returns the number of nodes of the cluster, running or not.
     * <p>
     * This includes the initial nodes and every node added later.
     * </p>
     *
     * @return the number of nodes.
     */
    int size();

    /**
     * Returns the node with the given index.
     *
     * @param index the index of the node.
     * @return the driver controlling that node.
     * @throws IndexOutOfBoundsException if no node has that index.
     */
    JGroupsNodeDriver node(int index);

    /**
     * Adds a node running the given version, without starting it.
     * <p>
     * The node gets the next free index. It joins the cluster once {@link JGroupsNodeDriver#start()} is called, so a
     * test can prepare it before it joins.
     * </p>
     *
     * @param version the version the new node runs.
     * @return the driver controlling the new node.
     * @throws IllegalArgumentException if the cluster already holds 10 nodes, the most a cluster can hold.
     */
    JGroupsNodeDriver add(JGroupsVersion version);
}
