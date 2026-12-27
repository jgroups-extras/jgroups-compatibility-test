package org.jgroups.compatibility;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.jgroups.compatibility.internal.TestUtil.awaitSameView;
import static org.jgroups.compatibility.internal.TestUtil.awaitView;

import org.jgroups.compatibility.internal.JGroupsClusterExtension;
import org.jgroups.compatibility.internal.dataset.Ring;
import org.jgroups.compatibility.operations.Drop;
import org.jgroups.compatibility.queries.ProtocolAttribute;

import java.time.Duration;
import java.util.List;

import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Verifies that partitions of a cluster on different JGroups versions merge back into one cluster.
 * <p>
 * A partition is a network split. Each side drops every message from the other side, so {@code FD_ALL3} on each side
 * suspects the other side and each side installs its own view with its own coordinator. Once the network heals,
 * {@code MERGE3} finds the other coordinator, and the coordinators merge both sides into one merge view.
 * </p>
 * <p>
 * The cluster has four nodes, two on the version given by {@code -Djgroups.cluster.from} and two on the version given
 * by {@code -Djgroups.cluster.to}. Each test starts them in an order that alternates the versions in the view, and
 * splits the view in halves, so each side holds both versions. The coordinator that leads the merge is the one with
 * the lower address, which differs from run to run.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
final class MergeAfterPartitionTest {

    // Short enough for a quick detection, long enough to survive a busy host.
    private static final String HEARTBEAT_TIMEOUT = "4s";
    private static final String HEARTBEAT_INTERVAL = "1s";
    // A member on the other side never answers, so every suspicion waits this long.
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
    // Grows on every coordinator that finds diverging views and asks GMS for a merge.
    // GMS then lets only the merge leader run it.
    private static final JGroupsQuery<Long> MERGE_EVENTS = ProtocolAttribute.number("num_merge_events", "MERGE3");
    // Grows on every member whose heartbeats from another member stop.
    private static final JGroupsQuery<Long> HEARTBEAT_SUSPECTS = ProtocolAttribute.number("num_suspect_events", "FD_ALL3");
    // True while a member takes part in a merge, until it installs the merge view or the merge is cancelled.
    private static final JGroupsQuery<Boolean> MERGE_IN_PROGRESS = ProtocolAttribute.flag("merge_in_progress", "GMS");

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
     * Verifies that two partitions, each with both versions, merge back into one merge view.
     * <p>
     * Each side suspects the other side through {@code FD_ALL3} and installs its own view, with the first member of
     * its half as the coordinator. After the network heals, every member installs the same merge view, whose subgroups
     * are the views of the two sides. One of the two coordinators leads the merge, and every member finishes its part
     * of it. Afterwards every member multicasts, and every member must receive all of those messages intact and in
     * order.
     * </p>
     *
     * @param ring    the order the nodes join, which decides the version of each side's coordinator.
     * @param cluster the cluster with two nodes on each version.
     * @throws AssertionError            if a coordinator did not suspect the other side through {@code FD_ALL3}, the
     *                                   members' view is not a merge of the two sides, or neither coordinator asked
     *                                   for a merge.
     * @throws ConditionTimeoutException if a side does not install its own view, the members do not agree on the
     *                                   merged view, a member does not finish the merge, or a member does not receive
     *                                   every message in time.
     */
    @ParameterizedTest
    @EnumSource(Ring.class)
    void testPartitionsMergeBack(Ring ring, JGroupsClusterDriver cluster) {
        List<JGroupsNodeDriver> members = ring.form(cluster);
        // Both halves of the view alternate the versions.
        List<JGroupsNodeDriver> left = members.subList(0, 2);
        List<JGroupsNodeDriver> right = members.subList(2, members.size());
        // The first member of each half becomes the coordinator of its side.
        // Either one may ask for the merge, so the test counts the events of both.
        List<JGroupsNodeDriver> coordinators = List.of(left.getFirst(), right.getFirst());
        long mergesBefore = merges(coordinators);
        List<Long> heartbeatSuspectsBefore = suspects(coordinators);

        // Split the network.
        // Each side drops every message from the other side.
        for (JGroupsNodeDriver member : left) {
            member.execute(Drop.from(right));
        }
        for (JGroupsNodeDriver member : right) {
            member.execute(Drop.from(left));
        }

        // Each side suspects the other side and installs a view of its own.
        awaitView(left, VIEW_TIMEOUT);
        awaitView(right, VIEW_TIMEOUT);

        // Each coordinator times out on both members of the other side.
        // So the split went through FD_ALL3, as a real network failure does.
        List<Long> heartbeatSuspectsAfter = suspects(coordinators);
        for (int i = 0; i < coordinators.size(); i++) {
            assertThat(heartbeatSuspectsAfter.get(i))
                    .as("FD_ALL3 suspect events emitted by %s", coordinators.get(i))
                    .isGreaterThan(heartbeatSuspectsBefore.get(i));
        }

        // Heal the network.
        // Only a merge brings the two views together.
        for (JGroupsNodeDriver member : members) {
            member.execute(Drop.clear());
        }
        awaitSameView(members, MERGE_TIMEOUT);

        // Every member installed the same view, so the first one's view stands for all.
        assertThat(members.getFirst().view())
                .as("view of %s after the merge", members.getFirst())
                .isInstanceOfSatisfying(JGroupsView.Merge.class, merge -> assertThat(merge.subgroups())
                        .as("subgroups of %s", merge)
                        .map(MergeAfterPartitionTest::memberIndices)
                        .containsExactlyInAnyOrder(indices(left), indices(right)));
        assertThat(merges(coordinators))
                .as("MERGE3 merge events emitted by %s", coordinators)
                .isGreaterThan(mergesBefore);

        // A member clears its merge right after installing the merge view.
        // One that still holds it would turn down the next merge.
        await().atMost(VIEW_TIMEOUT).untilAsserted(() -> {
            for (JGroupsNodeDriver member : members) {
                assertThat(member.query(MERGE_IN_PROGRESS))
                        .as("merge in progress on %s", member)
                        .isFalse();
            }
        });

        for (JGroupsNodeDriver sender : members) {
            for (int i = 0; i < MESSAGES; i++) {
                sender.multicast(PAYLOAD_SIZE);
            }
        }

        // Every node started fresh in this test, and no harness message was sent during the split.
        // So every count starts at 0, and a multicast is delivered to its sender as well.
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

    /**
     * Returns the merges some nodes led, added up.
     *
     * @param nodes the nodes to read.
     * @return the sum of their {@code MERGE3} merge events.
     */
    private static long merges(List<JGroupsNodeDriver> nodes) {
        return nodes.stream().mapToLong(node -> node.query(MERGE_EVENTS)).sum();
    }

    /**
     * Returns the {@code FD_ALL3} suspect events of some nodes.
     *
     * @param nodes the nodes to read.
     * @return the suspect events of each node, in the same order.
     */
    private static List<Long> suspects(List<JGroupsNodeDriver> nodes) {
        return nodes.stream().map(node -> node.query(HEARTBEAT_SUSPECTS)).toList();
    }

    /**
     * Returns the indices of a list of nodes, in the same order.
     *
     * @param nodes the nodes.
     * @return the index of each node.
     */
    private static List<Integer> indices(List<JGroupsNodeDriver> nodes) {
        return nodes.stream().map(JGroupsNodeDriver::index).toList();
    }

    /**
     * Returns the indices of a view's members, in view order.
     *
     * @param view a view.
     * @return the index of each member.
     */
    private static List<Integer> memberIndices(JGroupsView view) {
        return view.members().stream().map(JGroupsView.Member::index).toList();
    }
}
