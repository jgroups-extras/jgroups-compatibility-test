package org.jgroups.compatibility;

import java.io.Serializable;
import java.util.Collections;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * The digest of a node: for every member, the messages the node delivered and received from it.
 *
 * <p>
 * Two nodes agree on what was delivered when their digests are equal. Members are identified by their index in the
 * cluster, so digests of nodes on different versions can be compared directly.
 * </p>
 *
 * @param members the sequence numbers of each member, by index.
 * @author José Bolina
 * @since 1.0
 */
public record JGroupsDigest(SortedMap<Integer, Seqnos> members) implements Serializable {

    public JGroupsDigest {
        members = Collections.unmodifiableSortedMap(members);
    }

    /**
     * Creates a digest from the sequence numbers of each member.
     *
     * @param members the sequence numbers by member index.
     * @return the digest.
     */
    public static JGroupsDigest of(Map<Integer, Seqnos> members) {
        return new JGroupsDigest(new TreeMap<>(members));
    }

    @Override
    public String toString() {
        // Same layout as JGroups' own Digest, with indices instead of addresses
        return members.entrySet().stream()
                .map(e -> String.format("%d: [%d (%d)]", e.getKey(), e.getValue().delivered(), e.getValue().received()))
                .collect(Collectors.joining(", "));
    }

    /**
     * The sequence numbers of one member.
     *
     * @param delivered the highest sequence number delivered from the member.
     * @param received  the highest sequence number received from the member.
     */
    public record Seqnos(long delivered, long received) implements Serializable { }
}
