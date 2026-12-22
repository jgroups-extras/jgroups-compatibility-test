package org.jgroups.compatibility;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import org.jgroups.compatibility.internal.JGroupsClusterExtension;

import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.assertj.core.api.SoftAssertions;
import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * Verifies a rolling upgrade from an older release to a newer version.
 *
 * <p>
 * The cluster starts with every node on the version given by {@code -Djgroups.cluster.from}. One node at a time is
 * stopped and replaced by a node on the version given by {@code -Djgroups.cluster.to}, until no node on the older
 * version is left. After every replacement the cluster must be whole again and messages must
 * cross between the new node and every other node, so each mixed state an operator passes through during an upgrade
 * is checked, including the coordinator moving from an older node to a newer one.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
final class RollingUpgradeTest {

    private static final int SIZE = 3;
    private static final int MESSAGES = 10;
    private static final int SMALL_PAYLOAD = 1_000;
    // Larger than the 60K frag_size of the stacks in stacks/, so every message is fragmented
    private static final int FRAGMENTED_PAYLOAD = 100_000;
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    // The lambda's body belongs to this class, so the cluster and its log directory take this class's name
    @RegisterExtension
    static final JGroupsClusterExtension CLUSTER = new JGroupsClusterExtension(() ->
            JGroupsClusterBuilder.configuration(JGroupsConfiguration.asDefault("stacks/tcp.xml"))
                    .version(JGroupsVersion.from())
                    .size(SIZE)
                    .build());

    /**
     * Verifies that a cluster on the older release can be upgraded to the newer version one node at a time.
     * <p>
     * The nodes are replaced in index order, so the first replacement removes the coordinator and the last one leaves
     * a cluster where only newer nodes remain, coordinated by the first node that was upgraded.
     * </p>
     *
     * @param cluster the cluster started on the older release, with {@link #SIZE} nodes.
     * @throws ConditionTimeoutException if the cluster does not form or the messages do not arrive in time after a
     *                                   replacement.
     * @throws AssertionError            if the upgraded cluster is not coordinated by the first upgraded node, or
     *                                   one of its members is not on the newer version.
     */
    @Test
    void testRollingUpgradeToNewVersion(JGroupsClusterDriver cluster) {
        for (int i = 0; i < SIZE; i++) {
            cluster.node(i).stop();
            JGroupsNodeDriver upgraded = cluster.add(JGroupsVersion.to());
            upgraded.start();

            awaitOneCluster(cluster);
            assertTrafficWith(cluster, upgraded);
        }

        JGroupsView view = cluster.node(SIZE).view();
        assertThat(view.coordinator().index())
                .as("index of the coordinator of %s", view)
                .isEqualTo(SIZE);
        assertThat(view.members())
                .extracting(member -> cluster.node(member.index()).version())
                .as("versions of the members of %s", view)
                .containsOnly(JGroupsVersion.to());
    }

    /**
     * Waits until every running node has the same view, made of exactly the running nodes.
     *
     * @param cluster the cluster under upgrade.
     * @throws ConditionTimeoutException if the running nodes do not agree on one view of {@link #SIZE} members in time.
     */
    private static void awaitOneCluster(JGroupsClusterDriver cluster) {
        await().atMost(TIMEOUT).untilAsserted(() -> {
            List<JGroupsView> views = running(cluster).stream().map(JGroupsNodeDriver::view).toList();
            // hasSize fails before getFirst() is evaluated, so an empty list never throws NoSuchElementException,
            // which Awaitility would not retry
            assertThat(views)
                    .as(() -> views(cluster))
                    .hasSize(SIZE)
                    .containsOnly(views.getFirst());
            assertThat(views.getFirst().members())
                    .as("members of %s", views.getFirst())
                    .hasSize(SIZE);
        });
    }

    /**
     * Verifies that messages cross in both directions between a newly started node and every other running node.
     * <p>
     * The new node multicasts small messages, and every other running node sends it unicasts larger than FRAG2's
     * fragment size. The new node's JVM and logical name are new, so every count involving it starts at zero and
     * must end exactly at the number of messages sent.
     * </p>
     *
     * @param cluster  the cluster under upgrade.
     * @param upgraded the node that was just started.
     * @throws ConditionTimeoutException if the messages do not all arrive in time.
     */
    private static void assertTrafficWith(JGroupsClusterDriver cluster, JGroupsNodeDriver upgraded) {
        List<JGroupsNodeDriver> others = running(cluster).stream().filter(node -> node.index() != upgraded.index()).toList();
        for (int i = 0; i < MESSAGES; i++) {
            upgraded.multicast(SMALL_PAYLOAD);
            for (JGroupsNodeDriver other : others) {
                other.send(upgraded.index(), FRAGMENTED_PAYLOAD);
            }
        }

        // More than MESSAGES would mean duplicates, so the counts must match exactly.
        // Soft assertions report every pair that is short, not only the first one.
        await().atMost(TIMEOUT).untilAsserted(() -> SoftAssertions.assertSoftly(softly -> {
            for (JGroupsNodeDriver other : others) {
                softly.assertThat(other.received(upgraded.index()))
                        .as("messages %s received from %s", other, upgraded)
                        .isEqualTo(MESSAGES);
                softly.assertThat(upgraded.received(other.index()))
                        .as("messages %s received from %s", upgraded, other)
                        .isEqualTo(MESSAGES);
            }
        }));
    }

    /**
     * Returns the nodes whose JVM is running.
     *
     * @param cluster the cluster to look at.
     * @return the running nodes, in index order.
     */
    private static List<JGroupsNodeDriver> running(JGroupsClusterDriver cluster) {
        return IntStream.range(0, cluster.size())
                .mapToObj(cluster::node)
                .filter(JGroupsNodeDriver::isRunning)
                .toList();
    }

    /**
     * Returns the views of the running nodes, for failure messages.
     *
     * @param cluster the cluster to look at.
     * @return one line per running node with its view.
     */
    private static String views(JGroupsClusterDriver cluster) {
        return running(cluster).stream()
                .map(node -> node + ": " + node.view())
                .collect(Collectors.joining(System.lineSeparator(), "views of the running nodes:" + System.lineSeparator(), ""));
    }
}
