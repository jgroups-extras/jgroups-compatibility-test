package org.jgroups.compatibility.internal.dataset;

import org.jgroups.compatibility.JGroupsClusterDriver;
import org.jgroups.compatibility.JGroupsNodeDriver;

/**
 * Who sends to whom in a two-node cluster, and how large each message's payload is.
 * <p>
 * The cluster must hold the node on the older version at index 0 and the node on the newer version at index 1. Every
 * payload size runs in both directions, so each version sends and receives. A fragmented payload is larger than a
 * fragment, so the stack splits each message and reassembles it on the receiver.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
public enum Transfer {
    OLD_TO_NEW(0, 1, 1_000),
    NEW_TO_OLD(1, 0, 1_000),
    OLD_TO_NEW_FRAGMENTED(0, 1, 30_000),
    NEW_TO_OLD_FRAGMENTED(1, 0, 30_000);

    private final int sender;
    private final int receiver;
    private final int payloadSize;

    /**
     * Creates a transfer.
     *
     * @param sender      the index of the sending node.
     * @param receiver    the index of the receiving node.
     * @param payloadSize the size of each message's payload.
     */
    Transfer(int sender, int receiver, int payloadSize) {
        this.sender = sender;
        this.receiver = receiver;
        this.payloadSize = payloadSize;
    }

    /**
     * Returns the node that sends.
     *
     * @param cluster the cluster with the older node at index 0 and the newer node at index 1.
     * @return the sending node.
     */
    public JGroupsNodeDriver sender(JGroupsClusterDriver cluster) {
        return cluster.node(sender);
    }

    /**
     * Returns the node that receives.
     *
     * @param cluster the cluster with the older node at index 0 and the newer node at index 1.
     * @return the receiving node.
     */
    public JGroupsNodeDriver receiver(JGroupsClusterDriver cluster) {
        return cluster.node(receiver);
    }

    /**
     * Returns the size of each message's payload.
     *
     * @return the payload size, in bytes.
     */
    public int payloadSize() {
        return payloadSize;
    }

    /**
     * Returns how many fragments the stack splits each message into.
     *
     * @param fragmentSize the stack's fragment size, in bytes.
     * @return the number of fragments, or 0 if the message is sent whole.
     */
    public int fragments(int fragmentSize) {
        return payloadSize > fragmentSize ? Math.ceilDiv(payloadSize, fragmentSize) : 0;
    }
}
