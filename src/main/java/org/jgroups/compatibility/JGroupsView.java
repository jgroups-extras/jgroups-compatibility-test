package org.jgroups.compatibility;

import org.jgroups.Address;
import org.jgroups.MergeView;
import org.jgroups.View;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The view installed on a node, with members identified by their index in the cluster.
 *
 * <p>
 * Two nodes agree on the membership when their views are equal, which means the views are of the same kind and have
 * the same id and the same members in the same order.
 * </p>
 *
 * <p>
 * A view is either a {@link Simple} view or a {@link Merge} view, which the coordinators install when partitions
 * merge back.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
public abstract sealed class JGroupsView implements Serializable {

    private final int id;
    private final List<Member> members;

    /**
     * Creates a view.
     *
     * @param id      the view id, as printed by JGroups.
     * @param members the members in view order, the coordinator first.
     * @throws IllegalArgumentException if {@code members} is empty.
     */
    private JGroupsView(int id, List<Member> members) {
        if (members.isEmpty())
            throw new IllegalArgumentException("View " + id + " has no members");
        this.id = id;
        this.members = List.copyOf(members);
    }

    /**
     * Returns an operation that reads the view installed on the node it runs on.
     *
     * @return the operation; its result is the node's view, or {@code null} if the node has no view yet.
     */
    static JGroupsOperation<JGroupsView> current() {
        return new Current();
    }

    /**
     * Returns the view id.
     *
     * @return the view id, as printed by JGroups.
     */
    public final int id() {
        return id;
    }

    /**
     * Returns the coordinator of the view.
     *
     * @return the coordinator, always the first member.
     */
    public final Member coordinator() {
        return members.getFirst();
    }

    /**
     * Returns the members of the view.
     *
     * @return the members in view order, the coordinator first; the list cannot be modified.
     */
    public final List<Member> members() {
        return members;
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof JGroupsView other
                && getClass() == other.getClass()
                && id == other.id
                && Objects.equals(members, other.members);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, members);
    }

    @Override
    public String toString() {
        return String.format("%s[id=%d, members=%s]", getClass().getSimpleName(), id, members);
    }

    /**
     * A view installed when members join, leave or are removed.
     *
     * @author José Bolina
     * @since 1.0
     */
    public static final class Simple extends JGroupsView {

        /**
         * Creates a view.
         *
         * @param id      the view id, as printed by JGroups.
         * @param members the members in view order, the coordinator first.
         * @throws IllegalArgumentException if {@code members} is empty.
         */
        private Simple(int id, List<Member> members) {
            super(id, members);
        }
    }

    /**
     * A view installed when partitions merge back into one cluster.
     *
     * <p>
     * Every member of a merge view receives the same view, subgroups included.
     * </p>
     *
     * @author José Bolina
     * @since 1.0
     */
    public static final class Merge extends JGroupsView {

        private final List<JGroupsView> subgroups;

        /**
         * Creates a merge view.
         *
         * @param id        the view id.
         * @param members   the members in view order.
         * @param subgroups the views of the partitions that merged.
         */
        private Merge(int id, List<Member> members, List<JGroupsView> subgroups) {
            super(id, members);
            this.subgroups = List.copyOf(subgroups);
        }

        /**
         * Returns the views the partitions held before the merge.
         *
         * @return one view per merged partition, in the order JGroups lists them; the list cannot be modified.
         */
        public List<JGroupsView> subgroups() {
            return subgroups;
        }

        @Override
        public boolean equals(Object o) {
            return super.equals(o) && subgroups.equals(((Merge) o).subgroups);
        }

        @Override
        public int hashCode() {
            return 31 * super.hashCode() + subgroups.hashCode();
        }

        @Override
        public String toString() {
            return String.format("Merge[id=%d, members=%s, subgroups=%s]", id(), members(), subgroups);
        }
    }

    /**
     * A member of a view.
     *
     * @param index the index of the member's node in the cluster.
     * @param name  the logical name of the member.
     */
    public record Member(int index, String name) implements Serializable { }

    /**
     * Reads the view installed on the node.
     */
    private record Current() implements JGroupsOperation<JGroupsView> {

        @Override
        public JGroupsView apply(JGroupsNodeContext ctx) {
            View view = ctx.channel().getView();
            return view == null ? null : of(view, ctx);
        }

        /**
         * Converts a JGroups view, using the node's own version of JGroups.
         *
         * @param view a view installed on the node.
         * @param ctx  the node, which maps addresses to indices.
         * @return the view, a {@link Merge} view if JGroups installed a merge view.
         * @throws IllegalArgumentException if a member is not a node of the cluster.
         */
        private static JGroupsView of(View view, JGroupsNodeContext ctx) {
            List<Member> members = new ArrayList<>(view.size());
            for (Address address : view.getMembers()) {
                members.add(new Member(ctx.index(address), String.valueOf(address)));
            }

            int id = Math.toIntExact(view.getViewId().getId());
            if (view instanceof MergeView merge) {
                List<JGroupsView> subgroups = merge.getSubgroups().stream()
                        .map(subgroup -> of(subgroup, ctx))
                        .toList();
                return new Merge(id, members, subgroups);
            }

            return new Simple(id, members);
        }
    }
}
