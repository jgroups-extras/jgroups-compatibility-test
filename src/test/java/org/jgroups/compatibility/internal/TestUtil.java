package org.jgroups.compatibility.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import org.jgroups.compatibility.JGroupsNodeDriver;
import org.jgroups.compatibility.JGroupsView;

import java.time.Duration;
import java.util.List;

import org.awaitility.core.ConditionTimeoutException;

/**
 * Waits and checks shared by the tests of several classes.
 *
 * @author José Bolina
 * @since 1.0
 */
public final class TestUtil {

    private TestUtil() { }

    /**
     * Waits until every given node has installed a view with exactly the given nodes, in the given order.
     *
     * @param members the nodes the view must hold, in view order; each of them must be running.
     * @param timeout how long the nodes have to agree on the view.
     * @throws ConditionTimeoutException if any of the nodes has a different view at the timeout.
     */
    public static void awaitView(List<JGroupsNodeDriver> members, Duration timeout) {
        List<Integer> indices = members.stream().map(JGroupsNodeDriver::index).toList();
        await().atMost(timeout).untilAsserted(() -> {
            for (JGroupsNodeDriver member : members) {
                assertThat(member.view().members())
                        .as("view of %s", member)
                        .extracting(JGroupsView.Member::index)
                        .containsExactlyElementsOf(indices);
            }
        });
    }

    /**
     * Waits until every given node has installed the same view, holding exactly the given nodes in any order.
     * <p>
     * A merge orders the members of the view it installs by their addresses, so a test cannot know the order in
     * advance.
     * </p>
     *
     * @param members the nodes the view must hold; each of them must be running.
     * @param timeout how long the nodes have to agree on the view.
     * @throws ConditionTimeoutException if any of the nodes has a different view at the timeout.
     */
    public static void awaitSameView(List<JGroupsNodeDriver> members, Duration timeout) {
        List<Integer> indices = members.stream().map(JGroupsNodeDriver::index).toList();
        await().atMost(timeout).untilAsserted(() -> {
            JGroupsNodeDriver first = members.getFirst();
            JGroupsView view = first.view();
            assertThat(view.members())
                    .as("view of %s", first)
                    .extracting(JGroupsView.Member::index)
                    .containsExactlyInAnyOrderElementsOf(indices);
            // Equal views have the same identifier, coordinator and members.
            for (JGroupsNodeDriver member : members.subList(1, members.size())) {
                assertThat(member.view()).as("view of %s", member).isEqualTo(view);
            }
        });
    }
}
