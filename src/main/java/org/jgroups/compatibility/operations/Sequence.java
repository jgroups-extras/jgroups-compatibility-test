package org.jgroups.compatibility.operations;

import org.jgroups.compatibility.JGroupsNodeContext;
import org.jgroups.compatibility.JGroupsOperation;

import java.util.List;

/**
 * Runs several operations on a node in one call.
 *
 * <p>
 * The operations run one after the other on the node, with no round trip to the test JVM in between. Nothing else
 * the test does can happen between two steps, which matters when the steps race with the cluster, for example
 * installing a view and then letting a pending join through.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
public final class Sequence {

    private Sequence() { }

    /**
     * Returns an operation that runs the given operations in order.
     *
     * @param steps the operations to run.
     * @return the operation; it stops at the first step that fails.
     */
    public static JGroupsOperation<Void> of(JGroupsOperation<?>... steps) {
        return new Steps(List.of(steps));
    }

    /**
     * Runs the steps in order and discards their results.
     *
     * @param steps the operations to run.
     */
    private record Steps(List<JGroupsOperation<?>> steps) implements JGroupsOperation<Void> {

        @Override
        public Void apply(JGroupsNodeContext ctx) throws Exception {
            for (JGroupsOperation<?> step : steps) {
                step.apply(ctx);
            }
            return null;
        }
    }
}
