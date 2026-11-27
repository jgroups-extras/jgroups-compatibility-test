package org.jgroups.compatibility;

import static org.testng.Assert.assertEquals;

import org.jgroups.util.Util;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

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
@Test
public class RollingUpgradeTest {

    private static final int SIZE = 3;
    private static final int MESSAGES = 10;
    private static final int SMALL_PAYLOAD = 1_000;
    // Larger than FRAG2's frag_size (60K) in stacks/default-tcp.xml, so every message is fragmented
    private static final int FRAGMENTED_PAYLOAD = 100_000;
    private static final long TIMEOUT = 10_000;

    // Built in startCluster(): TestNG instantiates every class of a scanned package, also in suites that select none
    // of its methods, and resolving the version there would fail those suites or hide the error's message
    private JGroupsClusterDriver cluster;

    /**
     * Starts the cluster on the older release before any test method runs.
     */
    @BeforeClass
    void startCluster() {
        cluster = JGroupsClusterBuilder.configuration("stacks/default-tcp.xml")
                .version(JGroupsVersion.from())
                .size(SIZE)
                .build();
        cluster.start();
    }

    /**
     * Stops every node the test class started, also when a test method failed.
     */
    @AfterClass(alwaysRun = true)
    void stopCluster() {
        if (cluster != null)
            cluster.stop();
    }

    /**
     * Verifies that a cluster on the older release can be upgraded to the newer version one node at a time.
     * <p>
     * The nodes are replaced in index order, so the first replacement removes the coordinator and the last one leaves
     * a cluster where only newer nodes remain, coordinated by the first node that was upgraded.
     * </p>
     *
     * @throws Exception if the cluster does not form or the messages do not arrive in time after a replacement.
     */
    public void testRollingUpgradeToNewVersion() throws Exception {
        for (int i = 0; i < SIZE; i++) {
            cluster.node(i).stop();
            JGroupsNodeDriver upgraded = cluster.add(JGroupsVersion.to());
            upgraded.start();

            awaitOneCluster();
            assertTrafficWith(upgraded);
        }

        JGroupsView view = cluster.node(SIZE).view();
        assertEquals(view.coordinator().index(), SIZE, "the first upgraded node is not the coordinator in " + view);
        for (JGroupsView.Member member : view.members()) {
            assertEquals(cluster.node(member.index()).version(), JGroupsVersion.to(), member + " is not on " + JGroupsVersion.to());
        }
    }

    /**
     * Waits until every running node has the same view, made of exactly the running nodes.
     *
     * @throws Exception if the running nodes do not agree on one view of {@link #SIZE} members in time.
     */
    private void awaitOneCluster() throws Exception {
        Util.waitUntil(TIMEOUT, 100,
                       () -> {
                           List<JGroupsView> views = running().stream().map(JGroupsNodeDriver::view).toList();
                           return views.stream().distinct().count() == 1 && views.getFirst().members().size() == SIZE;
                       },
                       () -> "running nodes do not form one cluster of " + SIZE + ":" + views());
    }

    /**
     * Verifies that messages cross in both directions between a newly started node and every other running node.
     * <p>
     * The new node multicasts small messages, and every other running node sends it unicasts larger than FRAG2's
     * fragment size. The new node's JVM and logical name are new, so every count involving it starts at zero and
     * must end exactly at the number of messages sent.
     * </p>
     *
     * @param upgraded the node that was just started.
     * @throws Exception if the messages do not all arrive in time.
     */
    private void assertTrafficWith(JGroupsNodeDriver upgraded) throws Exception {
        List<JGroupsNodeDriver> others = running().stream().filter(node -> node.index() != upgraded.index()).toList();
        for (int i = 0; i < MESSAGES; i++) {
            upgraded.multicast(SMALL_PAYLOAD);
            for (JGroupsNodeDriver other : others) {
                other.send(upgraded.index(), FRAGMENTED_PAYLOAD);
            }
        }

        // More than MESSAGES would mean duplicates, so the counts must match exactly
        Util.waitUntil(TIMEOUT, 100,
                       () -> others.stream().allMatch(other -> other.received(upgraded.index()) == MESSAGES
                               && upgraded.received(other.index()) == MESSAGES),
                       () -> others.stream()
                               .map(other -> String.format("%s received %d from %s, %s received %d from %s",
                                                           other, other.received(upgraded.index()), upgraded,
                                                           upgraded, upgraded.received(other.index()), other))
                               .collect(Collectors.joining(System.lineSeparator(),
                                                           "expected " + MESSAGES + " messages each way:" + System.lineSeparator(), "")));
    }

    /**
     * Returns the nodes whose JVM is running.
     *
     * @return the running nodes, in index order.
     */
    private List<JGroupsNodeDriver> running() {
        return IntStream.range(0, cluster.size())
                .mapToObj(cluster::node)
                .filter(JGroupsNodeDriver::isRunning)
                .toList();
    }

    /**
     * Returns the views of the running nodes, for failure messages.
     *
     * @return one line per running node with its view.
     */
    private String views() {
        return running().stream()
                .map(node -> node + ": " + node.view())
                .collect(Collectors.joining(System.lineSeparator(), System.lineSeparator(), ""));
    }
}
