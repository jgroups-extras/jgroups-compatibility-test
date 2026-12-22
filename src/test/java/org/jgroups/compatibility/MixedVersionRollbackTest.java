package org.jgroups.compatibility;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import org.jgroups.compatibility.internal.JGroupsClusterExtension;

import java.time.Duration;

import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * Verifies that a node on an older release joins a cluster on a newer version.
 * <p>
 * The cluster starts on the version given by {@code -Djgroups.cluster.to}, and a node on the version given by
 * {@code -Djgroups.cluster.from} joins it. This is the state a cluster is in when a rolling
 * upgrade is rolled back: the upgraded nodes hold the coordinator role while nodes on the older release rejoin. It
 * complements {@link MixedVersionTest}, where the older node is the coordinator.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
final class MixedVersionRollbackTest {

    private static final int MESSAGES = 10;
    private static final int SMALL_PAYLOAD = 1_000;
    // Larger than the 60K frag_size of the stacks in stacks/, so every message is fragmented
    private static final int FRAGMENTED_PAYLOAD = 100_000;

    // The lambda's body belongs to this class, so the cluster and its log directory take this class's name
    @RegisterExtension
    static final JGroupsClusterExtension CLUSTER = new JGroupsClusterExtension(() ->
            JGroupsClusterBuilder.configuration(JGroupsConfiguration.asDefault("stacks/tcp.xml"))
                    .version(JGroupsVersion.to())
                    .size(1)
                    .build());

    /**
     * Verifies that a node on the older release joins a coordinator on the newer version and exchanges messages with
     * it in both directions.
     * <p>
     * The messages are only sent once the join succeeded, so a failed join fails this test once, for its own cause.
     * </p>
     *
     * @param cluster the cluster started on the newer version, with one node.
     * @throws AssertionError            if the nodes disagree on the view, the newer node is not the coordinator, or
     *                                   the view holds other members.
     * @throws ConditionTimeoutException if the messages do not all arrive in time.
     */
    @Test
    void testOldNodeJoinsNewCoordinatorAndExchangesMessages(JGroupsClusterDriver cluster) {
        JGroupsNodeDriver newer = cluster.node(0);
        JGroupsNodeDriver older = cluster.add(JGroupsVersion.from());
        older.start();

        assertJoined(newer, older);
        assertMessagesCrossVersions(newer, older);
    }

    /**
     * Asserts that the joiner and the coordinator form a view of exactly the two of them, led by the coordinator.
     * <p>
     * An older joiner that cannot decode the newer coordinator's join response, or a newer coordinator that cannot
     * decode the older join request, never reaches this state.
     * </p>
     *
     * @param coordinator the node on the newer version the cluster started with.
     * @param joiner      the node on the older release that joined it.
     * @throws AssertionError if the nodes disagree on the view, the coordinator does not lead it, or the view holds
     *                        other members.
     */
    private static void assertJoined(JGroupsNodeDriver coordinator, JGroupsNodeDriver joiner) {
        JGroupsView view = joiner.view();
        assertThat(view)
                .as("view of the joiner, compared with the coordinator's")
                .isEqualTo(coordinator.view());
        assertThat(view.coordinator().index())
                .as("index of the coordinator of %s, expected the newer node", view)
                .isEqualTo(coordinator.index());
        assertThat(view.members())
                .extracting(JGroupsView.Member::index)
                .as("indices of the members of %s", view)
                .containsExactly(coordinator.index(), joiner.index());
    }

    /**
     * Asserts that messages between the two nodes arrive intact in both directions, with the newer node as
     * coordinator.
     * <p>
     * Each node multicasts small messages and sends unicasts larger than FRAG2's fragment size to the other node. A
     * message counts as received only if its payload arrived unchanged.
     * </p>
     *
     * @param newer the coordinator, on the newer version.
     * @param older the node on the older release.
     * @throws ConditionTimeoutException if the messages do not all arrive in time.
     */
    private static void assertMessagesCrossVersions(JGroupsNodeDriver newer, JGroupsNodeDriver older) {
        for (int i = 0; i < MESSAGES; i++) {
            newer.multicast(SMALL_PAYLOAD);
            newer.send(older.index(), FRAGMENTED_PAYLOAD);
            older.multicast(SMALL_PAYLOAD);
            older.send(newer.index(), FRAGMENTED_PAYLOAD);
        }

        // Each node receives the other's multicasts and unicasts; more than that would mean duplicates
        long expected = 2L * MESSAGES;
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(newer.received(older.index())).as("messages newer received from older").isEqualTo(expected);
            assertThat(older.received(newer.index())).as("messages older received from newer").isEqualTo(expected);
        });
    }
}
