package org.jgroups.compatibility.operations;

import org.jgroups.Address;
import org.jgroups.compatibility.JGroupsDigest;
import org.jgroups.compatibility.JGroupsNodeContext;
import org.jgroups.compatibility.JGroupsOperation;
import org.jgroups.protocols.pbcast.GMS;
import org.jgroups.util.Digest;

import java.util.HashMap;
import java.util.Map;

/**
 * Operations that read a node's digest.
 *
 * <p>
 * The digest says, for every member, which messages the node delivered and received from it. Nodes that agree on the
 * digest agree on what was delivered, which shows misread join responses or state that no view comparison shows.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
public final class Digests {

    private Digests() { }

    /**
     * Returns an operation that reads the node's current digest.
     *
     * @return the operation; its result has an entry for every member the node has a digest for.
     */
    public static JGroupsOperation<JGroupsDigest> read() {
        return new Read();
    }

    /**
     * Reads the digest GMS reports for the node.
     */
    private record Read() implements JGroupsOperation<JGroupsDigest> {

        @Override
        public JGroupsDigest apply(JGroupsNodeContext ctx) {
            GMS gms = ctx.channel().getProtocolStack().findProtocol(GMS.class);
            Digest digest = gms.getDigest();
            Map<Integer, JGroupsDigest.Seqnos> members = new HashMap<>();
            for (Address member : digest.getMembersRaw()) {
                long[] seqnos = digest.get(member);
                if (seqnos != null)
                    members.put(ctx.index(member), new JGroupsDigest.Seqnos(seqnos[0], seqnos[1]));
            }
            return JGroupsDigest.of(members);
        }
    }
}
