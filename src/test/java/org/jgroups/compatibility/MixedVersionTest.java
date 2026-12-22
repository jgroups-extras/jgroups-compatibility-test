package org.jgroups.compatibility;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import org.jgroups.compatibility.internal.JGroupsClusterExtension;

import java.time.Duration;

import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * Verifies that a cluster whose members run different JGroups versions forms and exchanges messages.
 * <p>
 * The cluster starts on the version given by {@code -Djgroups.cluster.from}, and nodes on the version given by
 * {@code -Djgroups.cluster.to} join it. This is the state a cluster is in during a rolling upgrade: if the two versions cannot form one cluster and exchange messages,
 * users cannot upgrade one node at a time.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
final class MixedVersionTest {

    private static final int MESSAGES = 10;
    private static final int SMALL_PAYLOAD = 1_000;
    // Larger than the 60K frag_size of the stacks in stacks/, so every message is fragmented
    private static final int FRAGMENTED_PAYLOAD = 100_000;

    @RegisterExtension
    static final JGroupsClusterExtension CLUSTER = new JGroupsClusterExtension(() ->
            JGroupsClusterBuilder.configuration(JGroupsConfiguration.asDefault("stacks/tcp.xml"))
                    .version(JGroupsVersion.from())
                    .size(1)
                    .build());

    /**
     * Verifies that a node on the newer version joins a coordinator on the older release and exchanges messages with
     * it in both directions.
     * <p>
     * The messages are only sent once the join succeeded, so a failed join fails this test once, for its own cause.
     * </p>
     *
     * @param cluster the cluster started on the older release, with one node.
     * @throws AssertionError            if the nodes disagree on the view, the older node is not the coordinator, or
     *                                   the view holds other members.
     * @throws ConditionTimeoutException if the messages do not all arrive in time.
     */
    @Test
    void testNewNodeJoinsOldCoordinatorAndExchangesMessages(JGroupsClusterDriver cluster) {
        JGroupsNodeDriver older = cluster.node(0);
        JGroupsNodeDriver newer = cluster.add(JGroupsVersion.to());
        newer.start();

        assertJoined(older, newer);
        assertMessagesCrossVersions(older, newer);
    }

    /**
     * Asserts that the joiner and the coordinator form a view of exactly the two of them, led by the coordinator.
     * <p>
     * A joiner that cannot decode the coordinator's join response, or a coordinator that cannot decode the join
     * request, never reaches this state.
     * </p>
     *
     * @param coordinator the node the cluster started with.
     * @param joiner      the node that joined it.
     * @throws AssertionError if the nodes disagree on the view, the coordinator does not lead it, or the view holds
     *                        other members.
     */
    private static void assertJoined(JGroupsNodeDriver coordinator, JGroupsNodeDriver joiner) {
        JGroupsView view = joiner.view();
        assertThat(view)
                .as("view of the joiner, compared with the coordinator's")
                .isEqualTo(coordinator.view());
        assertThat(view.coordinator().index())
                .as("index of the coordinator of %s, expected the older node", view)
                .isEqualTo(coordinator.index());
        assertThat(view.members())
                .extracting(JGroupsView.Member::index)
                .as("indices of the members of %s", view)
                .containsExactly(coordinator.index(), joiner.index());
    }

    /**
     * Asserts that messages between the two nodes arrive intact in both directions.
     * <p>
     * Each node multicasts small messages and sends unicasts larger than FRAG2's fragment size to the other node, so
     * both the multicast and unicast paths and the reassembly of fragments cross the version boundary. A message
     * counts as received only if its payload arrived unchanged, so a misread header or payload never counts.
     * </p>
     *
     * @param older the node on the older release.
     * @param newer the node on the newer version.
     * @throws ConditionTimeoutException if the messages do not all arrive in time.
     */
    private static void assertMessagesCrossVersions(JGroupsNodeDriver older, JGroupsNodeDriver newer) {
        for (int i = 0; i < MESSAGES; i++) {
            older.multicast(SMALL_PAYLOAD);
            older.send(newer.index(), FRAGMENTED_PAYLOAD);
            newer.multicast(SMALL_PAYLOAD);
            newer.send(older.index(), FRAGMENTED_PAYLOAD);
        }

        // Each node receives the other's multicasts and unicasts; more than that would mean duplicates
        long expected = 2L * MESSAGES;
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(newer.received(older.index())).as("messages newer received from older").isEqualTo(expected);
            assertThat(older.received(newer.index())).as("messages older received from newer").isEqualTo(expected);
        });
    }
}
