package org.jgroups.compatibility;

import org.jgroups.Address;
import org.jgroups.JChannel;

/**
 * The node a {@link JGroupsOperation} runs on.
 *
 * @author José Bolina
 * @since 1.0
 */
public sealed interface JGroupsNodeContext permits NodeAgent.Context {

    /**
     * Returns the node's channel.
     *
     * @return the channel, connected or still connecting.
     */
    JChannel channel();

    /**
     * Returns the address of the node with the given index, as this node knows it.
     * <p>
     * The address comes from this node's view or, for a node that is still joining, from the members this node has
     * discovered.
     * </p>
     *
     * @param index the index of a node in the cluster.
     * @return the address of that node.
     * @throws IllegalArgumentException if the node with that index has no name yet, or this node does not know it.
     */
    Address address(int index);

    /**
     * Returns the index of the node with the given address.
     * <p>
     * This is the inverse of {@link #address(int)}. Operations use it to return members as indices, the way the rest
     * of the harness identifies nodes.
     * </p>
     *
     * @param address the address of a member, as this node knows it.
     * @return the index of that member's node.
     * @throws IllegalArgumentException if the address belongs to no node of the cluster.
     */
    int index(Address address);
}
