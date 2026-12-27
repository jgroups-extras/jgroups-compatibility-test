package org.jgroups.compatibility;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.jgroups.compatibility.internal.TestUtil.awaitSameView;
import static org.jgroups.compatibility.internal.TestUtil.awaitView;

import org.jgroups.compatibility.internal.JGroupsClusterExtension;
import org.jgroups.compatibility.internal.dataset.Ring;
import org.jgroups.compatibility.queries.ProtocolAttribute;

import java.time.Duration;
import java.util.List;

import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Verifies that nodes on different JGroups versions detect a paused node and install a view without it.
 * <p>
 * A paused node models a long stall, such as a garbage collection pause. Its process is stopped, but the operating
 * system keeps its sockets open, so {@code FD_SOCK2} notices nothing. Only {@code FD_ALL3} detects it, because the
 * node stops sending heartbeats. Once resumed, the node still holds its old view, and {@code MERGE3} must merge it back
 * into the cluster.
 * </p>
 * <p>
 * The cluster has four nodes, two on the version given by {@code -Djgroups.cluster.from} and two on the version given
 * by {@code -Djgroups.cluster.to}. Each test starts them in an order that alternates the versions in the view, so the
 * node that detects the pause runs the other version.
 * </p>
 * <p>
 * Pausing a process needs Unix signals, so the tests run only on Unix systems.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
@EnabledOnOs({OS.LINUX, OS.MAC})
final class PausedNodeFailureDetectionTest {

    // Short enough for a quick detection, long enough to survive a busy host.
    private static final String HEARTBEAT_TIMEOUT = "4s";
    private static final String HEARTBEAT_INTERVAL = "1s";
    // A paused node never answers, so every pause waits this long.
    private static final String VERIFY_TIMEOUT = "500ms";
    private static final Duration VIEW_TIMEOUT = Duration.ofSeconds(15);
    // Every test forms a new cluster, and its first node waits this long to find no one.
    // Joiners find the coordinator on loopback in milliseconds.
    private static final String JOIN_TIMEOUT = "1s";
    // MERGE3 checks for diverging views every 1.6 times the maximum interval.
    private static final String MERGE_MIN_INTERVAL = "1s";
    private static final String MERGE_MAX_INTERVAL = "3s";
    private static final Duration MERGE_TIMEOUT = Duration.ofSeconds(30);
    private static final int MESSAGES = 10;
    private static final int PAYLOAD_SIZE = 100;
    // Grows on every survivor that times out, but only the first unsuspected member acts on it.
    private static final JGroupsQuery<Long> HEARTBEAT_SUSPECTS = ProtocolAttribute.number("num_suspect_events", "FD_ALL3");
    // Must not grow, because a paused node keeps its sockets open.
    private static final JGroupsQuery<Long> SOCKET_SUSPECTS = ProtocolAttribute.number("num_suspect_events", "FD_SOCK2");
    // Grows only on the coordinator that starts the merge.
    private static final JGroupsQuery<Long> MERGE_EVENTS = ProtocolAttribute.number("num_merge_events", "MERGE3");

    @RegisterExtension
    static final JGroupsClusterExtension CLUSTER = new JGroupsClusterExtension(() ->
            JGroupsClusterBuilder.configuration(JGroupsConfiguration.asDefault("stacks/tcp.xml")
                            .property("jgroups.fd_all3.timeout", HEARTBEAT_TIMEOUT)
                            .property("jgroups.fd_all3.interval", HEARTBEAT_INTERVAL)
                            .property("jgroups.verify_suspect2.timeout", VERIFY_TIMEOUT)
                            .property("jgroups.merge3.min_interval", MERGE_MIN_INTERVAL)
                            .property("jgroups.merge3.max_interval", MERGE_MAX_INTERVAL)
                            .property("jgroups.gms.join_timeout", JOIN_TIMEOUT))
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
     * Verifies that the survivors remove a paused member through {@code FD_ALL3} alone.
     * <p>
     * The paused member runs the other version from the coordinator. The coordinator stops receiving its heartbeats,
     * suspects it and installs the view without it. No survivor's {@code FD_SOCK2} suspects anyone.
     * </p>
     * <p>
     * The member stays paused when the test ends, and the next cluster start stops it.
     * </p>
     *
     * @param ring    the order the nodes join, which decides the version of the paused member.
     * @param cluster the cluster with two nodes on each version.
     * @throws AssertionError            if the coordinator did not suspect the member through {@code FD_ALL3}, or a
     *                                   survivor suspected anyone through {@code FD_SOCK2}.
     * @throws ConditionTimeoutException if the survivors do not agree on a view without the paused member in time.
     */
    @ParameterizedTest
    @EnumSource(Ring.class)
    void testPausedMemberIsRemoved(Ring ring, JGroupsClusterDriver cluster) {
        List<JGroupsNodeDriver> members = ring.form(cluster);
        // Coordinator might be in the new version or in the old version.
        JGroupsNodeDriver coordinator = members.getFirst();
        List<JGroupsNodeDriver> survivors = List.of(coordinator, members.get(2), members.get(3));

        // Verify the attributes before the node is suspected.
        long heartbeatSuspectsBefore = coordinator.query(HEARTBEAT_SUSPECTS);
        List<Long> socketSuspectsBefore = survivors.stream().map(survivor -> survivor.query(SOCKET_SUSPECTS)).toList();

        // Pause the node.
        // This will freeze the process but keeps the socket open.
        members.get(1).pause();

        // Wait until the node is suspected and a new view is installed without it.
        awaitView(survivors, VIEW_TIMEOUT);

        // Assert that the node was suspected because of the heartbeats and not because of the socket is gone.
        // That is, we check this is FD_ALL3 kicking and not FD_SOCK2.
        assertThat(coordinator.query(HEARTBEAT_SUSPECTS))
                .as("FD_ALL3 suspect events emitted by %s", coordinator)
                .isGreaterThan(heartbeatSuspectsBefore);
        assertThat(survivors.stream().map(survivor -> survivor.query(SOCKET_SUSPECTS)).toList())
                .as("FD_SOCK2 suspect events emitted by %s", survivors)
                .containsExactlyElementsOf(socketSuspectsBefore);
    }

    /**
     * Verifies that the survivors remove a paused coordinator through {@code FD_ALL3} alone.
     * <p>
     * The member after the coordinator runs the other version. It is the first member left once the coordinator is
     * suspected, so it is the one that acts on the suspicion, takes over and installs the view without the paused
     * coordinator. No survivor's {@code FD_SOCK2} suspects anyone.
     * </p>
     * <p>
     * The coordinator stays paused when the test ends, and the next cluster start stops it.
     * </p>
     *
     * @param ring    the order the nodes join, which decides the version of the paused coordinator.
     * @param cluster the cluster with two nodes on each version.
     * @throws AssertionError            if the next member did not suspect the coordinator through {@code FD_ALL3}, or a
     *                                   survivor suspected anyone through {@code FD_SOCK2}.
     * @throws ConditionTimeoutException if the survivors do not agree on a view without the paused coordinator in time.
     */
    @ParameterizedTest
    @EnumSource(Ring.class)
    void testPausedCoordinatorIsRemoved(Ring ring, JGroupsClusterDriver cluster) {
        List<JGroupsNodeDriver> members = ring.form(cluster);
        // Every survivor times out, but only the first member left acts on it.
        // It becomes the new coordinator.
        JGroupsNodeDriver successor = members.get(1);
        List<JGroupsNodeDriver> survivors = members.subList(1, members.size());

        // Read the counters before the coordinator is suspected.
        long heartbeatSuspectsBefore = successor.query(HEARTBEAT_SUSPECTS);
        List<Long> socketSuspectsBefore = survivors.stream().map(survivor -> survivor.query(SOCKET_SUSPECTS)).toList();

        // Freeze the coordinator.
        // Its sockets stay open.
        members.getFirst().pause();

        // Wait until the successor installs a view without the previous coordinator.
        awaitView(survivors, VIEW_TIMEOUT);

        // FD_ALL3 detected the pause.
        // FD_SOCK2 saw no closed socket.
        assertThat(successor.query(HEARTBEAT_SUSPECTS))
                .as("FD_ALL3 suspect events emitted by %s", successor)
                .isGreaterThan(heartbeatSuspectsBefore);
        assertThat(survivors.stream().map(survivor -> survivor.query(SOCKET_SUSPECTS)).toList())
                .as("FD_SOCK2 suspect events emitted by %s", survivors)
                .containsExactlyElementsOf(socketSuspectsBefore);
    }

    /**
     * Verifies that a paused member merges back into the cluster once it resumes, and that messages flow again.
     * <p>
     * The paused member runs the other version from the coordinator. The survivors remove it, and it resumes with the
     * view it held before the pause. The coordinator receives its {@code MERGE3} information with that older view and
     * starts the merge. Afterwards every member multicasts, and every member must receive all of those messages intact
     * and in order.
     * </p>
     *
     * @param ring    the order the nodes join, which decides the version of the paused member.
     * @param cluster the cluster with two nodes on each version.
     * @throws AssertionError            if the coordinator did not start a merge.
     * @throws ConditionTimeoutException if the survivors do not remove the paused member, the members do not agree
     *                                   on the merged view, or a member does not receive every message in time.
     */
    @ParameterizedTest
    @EnumSource(Ring.class)
    void testResumedMemberMergesBack(Ring ring, JGroupsClusterDriver cluster) {
        List<JGroupsNodeDriver> members = ring.form(cluster);
        // The coordinator of the survivors runs the merge check.
        // The paused member is never a coordinator, so only this node starts the merge.
        JGroupsNodeDriver coordinator = members.getFirst();
        JGroupsNodeDriver paused = members.get(1);
        long mergesBefore = coordinator.query(MERGE_EVENTS);

        // Freeze the member and wait until the survivors remove it.
        paused.pause();
        awaitView(List.of(coordinator, members.get(2), members.get(3)), VIEW_TIMEOUT);

        // The resumed member still holds the view from before the pause.
        // Only a merge brings the two views together.
        paused.resume();
        awaitSameView(members, MERGE_TIMEOUT);
        assertThat(coordinator.query(MERGE_EVENTS))
                .as("MERGE3 merge events started by %s", coordinator)
                .isGreaterThan(mergesBefore);

        for (JGroupsNodeDriver sender : members) {
            for (int i = 0; i < MESSAGES; i++) {
                sender.multicast(PAYLOAD_SIZE);
            }
        }

        // Every node started fresh in this test, so every count starts at 0.
        // A multicast is delivered to its sender as well.
        await().atMost(VIEW_TIMEOUT).untilAsserted(() -> {
            for (JGroupsNodeDriver receiver : members) {
                for (JGroupsNodeDriver sender : members) {
                    assertThat(receiver.received(sender.index()))
                            .as("messages %s received from %s", receiver, sender)
                            .isEqualTo(MESSAGES);
                }
            }
        });
    }
}
