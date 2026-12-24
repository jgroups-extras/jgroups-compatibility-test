package org.jgroups.compatibility;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import org.jgroups.compatibility.internal.JGroupsClusterExtension;
import org.jgroups.compatibility.queries.ProtocolAttribute;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;

import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Verifies that nodes on different JGroups versions detect a killed node and install a view without it.
 * <p>
 * The cluster has four nodes, two on the version given by {@code -Djgroups.cluster.from} and two on the version given
 * by {@code -Djgroups.cluster.to}. Each test starts them in an order that alternates the versions in the view.
 * {@code FD_SOCK2} connects every member to the next one in the view, so in that order every node is watched by a
 * node on the other version. A killed node's sockets are closed by the operating system, its watcher suspects it at
 * once, and the suspicion, its verification and the new view all cross the version boundary.
 * </p>
 * <p>
 * {@code FD_ALL3} runs on both stacks too, but its timeout is far longer than the time a test waits for the new view.
 * A view installed in time therefore shows that {@code FD_SOCK2} detected the kill.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
final class FailureDetectionTest {

    // Longer than any wait in the test, so only FD_SOCK2 can detect a kill in time.
    private static final String HEARTBEAT_TIMEOUT = "60s";
    // A killed node never answers, so every kill waits this long.
    private static final String VERIFY_TIMEOUT = "500ms";
    private static final Duration VIEW_TIMEOUT = Duration.ofSeconds(10);
    // Grows only on the node that detected the kill.
    private static final JGroupsQuery<Long> SUSPECT_EVENTS = ProtocolAttribute.number("num_suspect_events", "FD_SOCK2");

    @RegisterExtension
    static final JGroupsClusterExtension CLUSTER = new JGroupsClusterExtension(() ->
            JGroupsClusterBuilder.configuration(JGroupsConfiguration.asDefault("stacks/tcp.xml")
                            .property("jgroups.fd_all3.timeout", HEARTBEAT_TIMEOUT)
                            .property("jgroups.verify_suspect2.timeout", VERIFY_TIMEOUT))
                    .version(JGroupsVersion.from())
                    .size(1)
                    .build());

    /**
     * Adds three nodes, so that indices 0 and 2 run the older version and indices 1 and 3 the newer.
     * <p>
     * The nodes are not started here. Each test starts the cluster in the order it needs.
     * </p>
     *
     * @param cluster the cluster started on the older release, with one node.
     */
    @BeforeAll
    static void addNodes(JGroupsClusterDriver cluster) {
        cluster.add(JGroupsVersion.to());
        cluster.add(JGroupsVersion.from());
        cluster.add(JGroupsVersion.to());
    }

    /**
     * Verifies that the survivors remove a killed coordinator and that the next member takes over.
     * <p>
     * The last member watches the coordinator and must suspect it. The member after the coordinator, on the other
     * version, becomes the coordinator and installs the view without the killed node.
     * </p>
     *
     * @param ring    the order the nodes join, which decides the version of the killed coordinator.
     * @param cluster the cluster with two nodes on each version.
     * @throws AssertionError            if the last member did not suspect the coordinator.
     * @throws ConditionTimeoutException if the survivors do not agree on a view without the coordinator in time.
     */
    @ParameterizedTest
    @EnumSource(Ring.class)
    void testKilledCoordinatorIsRemoved(Ring ring, JGroupsClusterDriver cluster) {
        List<JGroupsNodeDriver> members = ring.form(cluster);
        JGroupsNodeDriver coordinator = members.getFirst();
        JGroupsNodeDriver watcher = members.getLast();
        long suspectsBefore = watcher.query(SUSPECT_EVENTS);

        coordinator.kill();

        awaitView(members.subList(1, members.size()));
        assertThat(watcher.query(SUSPECT_EVENTS))
                .as("suspect events emitted by %s", watcher)
                .isGreaterThan(suspectsBefore);
    }

    /**
     * Verifies that the survivors remove a killed member that is not the coordinator.
     * <p>
     * The member before the killed one in the view watches it and must suspect it. Its suspicion goes to the
     * coordinator, which runs the killed member's version, so the watcher's {@code SUSPECT} crosses the version
     * boundary before the coordinator installs the view without the killed member.
     * </p>
     *
     * @param ring    the order the nodes join, which decides the version of the killed member.
     * @param cluster the cluster with two nodes on each version.
     * @throws AssertionError            if the watcher did not suspect the killed member.
     * @throws ConditionTimeoutException if the survivors do not agree on a view without the killed member in time.
     */
    @ParameterizedTest
    @EnumSource(Ring.class)
    void testKilledMemberIsRemoved(Ring ring, JGroupsClusterDriver cluster) {
        List<JGroupsNodeDriver> members = ring.form(cluster);
        JGroupsNodeDriver killed = members.get(2);
        JGroupsNodeDriver watcher = members.get(1);
        long suspectsBefore = watcher.query(SUSPECT_EVENTS);

        killed.kill();

        awaitView(List.of(members.get(0), watcher, members.get(3)));
        assertThat(watcher.query(SUSPECT_EVENTS))
                .as("suspect events emitted by %s", watcher)
                .isGreaterThan(suspectsBefore);
    }

    /**
     * Verifies that the survivors remove two adjacent members killed together.
     * <p>
     * The member before the first killed one watches it and must suspect it. It then fails to connect to the second
     * killed member, suspects that one as well, and connects to the next live member, the coordinator, which runs the
     * other version. The coordinator installs a view with the two survivors only.
     * </p>
     *
     * @param ring    the order the nodes join, which decides the versions of the survivors.
     * @param cluster the cluster with two nodes on each version.
     * @throws AssertionError            if the watcher did not suspect the killed members.
     * @throws ConditionTimeoutException if the survivors do not agree on a view without the killed members in time.
     */
    @ParameterizedTest
    @EnumSource(Ring.class)
    void testAdjacentKilledMembersAreRemoved(Ring ring, JGroupsClusterDriver cluster) {
        List<JGroupsNodeDriver> members = ring.form(cluster);
        JGroupsNodeDriver watcher = members.get(1);
        long suspectsBefore = watcher.query(SUSPECT_EVENTS);

        // The second kill can land before or after the watcher reaches the second member.
        // Both paths must end in the same view.
        members.get(2).kill();
        members.get(3).kill();

        awaitView(List.of(members.get(0), watcher));
        assertThat(watcher.query(SUSPECT_EVENTS))
                .as("suspect events emitted by %s", watcher)
                .isGreaterThan(suspectsBefore);
    }

    /**
     * Waits until every given node has installed a view with exactly the given nodes, in the given order.
     *
     * @param members the nodes the view must hold, in view order; each of them must be running.
     * @throws ConditionTimeoutException if any of the nodes has a different view at the timeout.
     */
    private static void awaitView(List<JGroupsNodeDriver> members) {
        List<Integer> indices = members.stream().map(JGroupsNodeDriver::index).toList();
        await().atMost(VIEW_TIMEOUT).untilAsserted(() -> {
            for (JGroupsNodeDriver member : members) {
                assertThat(member.view().members())
                        .as("view of %s", member)
                        .extracting(JGroupsView.Member::index)
                        .containsExactlyElementsOf(indices);
            }
        });
    }

    /**
     * The order the nodes join the cluster in, which is their order in the view.
     * <p>
     * Both orders alternate the versions, so every member's neighbours run the other version. They differ in which
     * version holds each position, such as the coordinator's.
     * </p>
     */
    enum Ring {
        OLD_FIRST(0, 1, 2, 3),
        NEW_FIRST(1, 0, 3, 2);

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
        List<JGroupsNodeDriver> form(JGroupsClusterDriver cluster) {
            cluster.stop();
            List<JGroupsNodeDriver> members = Arrays.stream(order).mapToObj(cluster::node).toList();
            // The first node becomes the coordinator.
            // Every later node joins at the end of the view.
            for (JGroupsNodeDriver member : members) {
                member.start();
            }
            awaitView(members);
            return members;
        }
    }
}
