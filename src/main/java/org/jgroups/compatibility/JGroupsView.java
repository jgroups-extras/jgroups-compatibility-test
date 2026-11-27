package org.jgroups.compatibility;

import java.util.List;
import java.util.Objects;

/**
 * The view installed on a node, with members identified by their index in the cluster.
 * <p>
 * Two nodes agree on the membership when their views are equal: same view id and same members in the same order.
 * </p>
 *
 * @param id          the view id, as printed by JGroups.
 * @param coordinator the coordinator, always the first member.
 * @param members     the members in view order.
 * @author José Bolina
 * @since 1.0
 */
public record JGroupsView(int id, Member coordinator, List<Member> members) {

    public JGroupsView {
        Objects.requireNonNull(coordinator, "coordinator");
        members = List.copyOf(members);
    }

    /**
     * A member of a view.
     *
     * @param index the index of the member's node in the cluster.
     * @param name  the logical name of the member.
     */
    public record Member(int index, String name) { }
}
