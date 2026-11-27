package org.jgroups.compatibility;

import static org.testng.Assert.assertEquals;

import org.jgroups.util.Util;

import java.util.List;

import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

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
@Test
public class MixedVersionTest {

    private static final int MESSAGES = 10;
    private static final int SMALL_PAYLOAD = 1_000;
    // Larger than FRAG2's frag_size (60K) in stacks/default-tcp.xml, so every message is fragmented
    private static final int FRAGMENTED_PAYLOAD = 100_000;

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
                .size(1)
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
     * Verifies that a node on the newer version joins a coordinator on the older release.
     * <p>
     * Both nodes must agree on the same view, with the older node as coordinator. A joiner that cannot decode the
     * coordinator's join response, or a coordinator that cannot decode the join request, never reaches this state.
     * </p>
     */
    public void testNewNodeJoinsOldCoordinator() {
        JGroupsNodeDriver coordinator = cluster.node(0);
        JGroupsNodeDriver joiner = cluster.add(JGroupsVersion.to());
        joiner.start();

        JGroupsView view = joiner.view();
        assertEquals(coordinator.view(), view, "coordinator and joiner disagree on the view");
        assertEquals(view.coordinator().index(), coordinator.index(), "the older node is not the coordinator");
        assertEquals(view.members().stream().map(JGroupsView.Member::index).toList(),
                     List.of(coordinator.index(), joiner.index()),
                     "unexpected members in " + view);
    }

    /**
     * Verifies that messages between the two versions arrive intact in both directions.
     * <p>
     * Each node multicasts small messages and sends unicasts larger than FRAG2's fragment size to the other node, so
     * both the multicast and unicast paths and the reassembly of fragments cross the version boundary. A message
     * counts as received only if its payload arrived unchanged, so a misread header or payload never counts.
     * </p>
     *
     * @throws Exception if the messages do not all arrive in time.
     */
    @Test(dependsOnMethods = "testNewNodeJoinsOldCoordinator")
    public void testMessagesCrossVersionsInBothDirections() throws Exception {
        JGroupsNodeDriver older = cluster.node(0);
        JGroupsNodeDriver newer = cluster.node(1);

        for (int i = 0; i < MESSAGES; i++) {
            older.multicast(SMALL_PAYLOAD);
            older.send(newer.index(), FRAGMENTED_PAYLOAD);
            newer.multicast(SMALL_PAYLOAD);
            newer.send(older.index(), FRAGMENTED_PAYLOAD);
        }

        // Each node receives the other's multicasts and unicasts; more than that would mean duplicates
        long expected = 2L * MESSAGES;
        Util.waitUntil(10_000, 100,
                       () -> newer.received(older.index()) == expected && older.received(newer.index()) == expected,
                       () -> String.format("expected %d messages each way, newer received %d from older, older received %d from newer",
                                           expected, newer.received(older.index()), older.received(newer.index())));
    }
}
