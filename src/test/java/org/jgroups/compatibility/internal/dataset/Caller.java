package org.jgroups.compatibility.internal.dataset;

import org.jgroups.compatibility.JGroupsClusterDriver;
import org.jgroups.compatibility.JGroupsNodeDriver;

/**
 * The node that makes a call, by the version it runs.
 * <p>
 * The cluster must hold a node on the older version at index 0 and a node on the newer version at index 1. Every
 * call then runs once from each version.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
public enum Caller {
    OLD(0),
    NEW(1);

    private final int index;

    /**
     * Creates a caller.
     *
     * @param index the index of the calling node.
     */
    Caller(int index) {
        this.index = index;
    }

    /**
     * Returns the calling node.
     *
     * @param cluster the cluster with an older node at index 0 and a newer node at index 1.
     * @return the calling node.
     */
    public JGroupsNodeDriver node(JGroupsClusterDriver cluster) {
        return cluster.node(index);
    }
}
