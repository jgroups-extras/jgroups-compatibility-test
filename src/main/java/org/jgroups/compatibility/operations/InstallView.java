package org.jgroups.compatibility.operations;

import org.jgroups.Address;
import org.jgroups.JChannel;
import org.jgroups.MergeView;
import org.jgroups.View;
import org.jgroups.ViewId;
import org.jgroups.compatibility.JGroupsNodeContext;
import org.jgroups.compatibility.JGroupsOperation;
import org.jgroups.protocols.pbcast.GMS;

import java.util.ArrayList;
import java.util.List;

/**
 * Operations that install a view on a node, as if the cluster had produced it.
 *
 * <p>
 * The view is installed only on the node the operation runs on. To make several nodes agree on it, run the same
 * operation on each of them while they share the same view.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
public final class InstallView {

    private InstallView() { }

    /**
     * Returns an operation that installs a MergeView of the given nodes, each merged from a subgroup of its own.
     * <p>
     * The first node is the coordinator. The MergeView's id follows the id of the view the node has, so nodes with
     * the same view install the same MergeView.
     * </p>
     *
     * @param members the indices of the members, in view order.
     * @return the operation; it fails if the node does not know one of the members.
     */
    public static JGroupsOperation<Void> merge(int... members) {
        return new Merge(members.clone());
    }

    /**
     * Installs a MergeView of the given members.
     *
     * @param members the indices of the members, in view order.
     */
    private record Merge(int[] members) implements JGroupsOperation<Void> {

        @Override
        public Void apply(JGroupsNodeContext ctx) {
            JChannel channel = ctx.channel();
            long current = channel.getView().getViewId().getId();

            List<Address> addresses = new ArrayList<>();
            List<View> subgroups = new ArrayList<>();
            for (int index : members) {
                Address address = ctx.address(index);
                addresses.add(address);
                subgroups.add(View.create(address, current, address));
            }

            MergeView view = new MergeView(new ViewId(addresses.get(0), current + 1), addresses, subgroups);
            GMS gms = channel.getProtocolStack().findProtocol(GMS.class);
            gms.installView(view);
            return null;
        }
    }
}
