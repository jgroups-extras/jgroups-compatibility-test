package org.jgroups.compatibility.internal.dataset;

import static org.jgroups.compatibility.internal.TestUtil.awaitView;

import org.jgroups.compatibility.JGroupsClusterDriver;
import org.jgroups.compatibility.JGroupsNodeDriver;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;

import org.awaitility.core.ConditionTimeoutException;

/**
 * The order the nodes of a four-node cluster join in, which is their order in the view.
 * <p>
 * The cluster must hold nodes 0 and 2 on one version and nodes 1 and 3 on the other. Both orders alternate the
 * versions, so every member's neighbours run the other version. They differ in which version holds each position, such
 * as the coordinator's.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
public enum Ring {
    OLD_FIRST(0, 1, 2, 3),
    NEW_FIRST(1, 0, 3, 2);

    // Each node returns from start once it joined, so the view settles quickly.
    private static final Duration VIEW_TIMEOUT = Duration.ofSeconds(10);

    private final int[] order;

    /**
     * Creates a join order.
     *
     * @param order the indices of the nodes, in the order they join.
     */
    Ring(int... order) {
        this.order = order;
    }

    /**
     * Stops every node, then starts them one at a time in this order and waits until they agree on the view.
     *
     * @param cluster the cluster with two nodes on each version.
     * @return the nodes in view order, the coordinator first.
     * @throws IllegalStateException     if a node fails to stop or start.
     * @throws ConditionTimeoutException if the nodes do not agree on the view in time.
     */
    public List<JGroupsNodeDriver> form(JGroupsClusterDriver cluster) {
        cluster.stop();
        List<JGroupsNodeDriver> members = Arrays.stream(order).mapToObj(cluster::node).toList();
        // The first node becomes the coordinator.
        // Every later node joins at the end of the view.
        for (JGroupsNodeDriver member : members) {
            member.start();
        }
        awaitView(members, VIEW_TIMEOUT);
        return members;
    }
}
