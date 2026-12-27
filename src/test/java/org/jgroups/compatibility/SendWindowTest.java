package org.jgroups.compatibility;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import org.jgroups.compatibility.internal.EnabledIfProtocol;
import org.jgroups.compatibility.internal.JGroupsClusterExtension;
import org.jgroups.compatibility.queries.ProtocolAttribute;
import org.jgroups.protocols.NAKACK4;
import org.jgroups.protocols.UNICAST4;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;

import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Verifies that the bounded send windows of {@code NAKACK4} and {@code UNICAST4} work between JGroups versions.
 * <p>
 * A sender keeps every message it sent in its send window until the receivers acknowledge it with {@code ACK}. A
 * sender whose window holds {@code capacity} unacknowledged messages blocks, until an {@code ACK} frees room.
 * </p>
 * <p>
 * The tests pause the receiver, like a consumer that cannot keep up. It acknowledges nothing, so the sender's window
 * fills and the sender blocks for sure. Once the receiver resumes, it delivers the messages and acknowledges them, and
 * the sender proceeds.
 * </p>
 * <p>
 * The cluster has two nodes, one on the version given by {@code -Djgroups.cluster.from} and one on the version given
 * by {@code -Djgroups.cluster.to}. Every test runs with each node as the sender. Pausing a process needs Unix signals,
 * so the tests run only on Unix systems.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
@EnabledOnOs({OS.LINUX, OS.MAC})
@EnabledIfProtocol({NAKACK4.class, UNICAST4.class})
final class SendWindowTest {

    // Small enough that a few sends fill the window.
    private static final String CAPACITY = "64";
    private static final int PAYLOAD_SIZE = 100;
    // Well past the window, so the sender blocks while the receiver is paused.
    private static final int MESSAGES = 200;
    private static final Duration BLOCK_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration DELIVERY_TIMEOUT = Duration.ofSeconds(15);
    // Grows when a sender starts to wait for room in its window.
    private static final JGroupsQuery<Long> MULTICAST_BLOCKINGS = ProtocolAttribute.number("num_blockings", "NAKACK4");
    private static final JGroupsQuery<Long> UNICAST_BLOCKINGS = ProtocolAttribute.number("num_blockings", "UNICAST4");

    @RegisterExtension
    static final JGroupsClusterExtension CLUSTER = new JGroupsClusterExtension(() ->
            JGroupsClusterBuilder.configuration(JGroupsConfiguration.asDefault(JGroupsConfiguration.DEFAULT_STACK)
                            .property("jgroups.nakack4.capacity", CAPACITY)
                            .property("jgroups.unicast4.capacity", CAPACITY))
                    .version(JGroupsVersion.from())
                    .size(1)
                    .build());

    /**
     * Adds and starts a node on the newer version, so that index 0 runs the older version and index 1 the newer.
     *
     * @param cluster the cluster started on the older release, with one node.
     */
    @BeforeAll
    static void addNode(JGroupsClusterDriver cluster) {
        cluster.add(JGroupsVersion.to()).start();
    }

    /**
     * Verifies that a multicast sender blocks on a full window, and proceeds once a slow receiver acknowledges.
     * <p>
     * The receiver is paused, so it acknowledges nothing. The sender fills its {@code NAKACK4} window and blocks. Once
     * the receiver resumes, it delivers and acknowledges every message, and the sender sends the rest.
     * </p>
     *
     * @param senderIndex the index of the sender, the other node receives.
     * @param cluster     the cluster with one node on each version.
     * @throws AssertionError            if the sender finished while the receiver was paused.
     * @throws ConditionTimeoutException if the sender does not block, or the receiver does not get every message in
     *                                   time.
     */
    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void testMulticastSenderBlocksOnFullWindow(int senderIndex, JGroupsClusterDriver cluster) {
        JGroupsNodeDriver sender = cluster.node(senderIndex);
        JGroupsNodeDriver receiver = cluster.node(1 - senderIndex);

        // The cluster lives through every test, so all counts are compared with their values before.
        long receivedBefore = receiver.received(sender.index());
        long blockingsBefore = sender.query(MULTICAST_BLOCKINGS);

        // Freeze the receiver.
        // It neither delivers nor acknowledges.
        receiver.pause();
        CompletableFuture<Void> sending;
        try {
            // The sends block once the window is full, so they run on another thread.
            sending = CompletableFuture.runAsync(() -> {
                for (int i = 0; i < MESSAGES; i++) {
                    sender.multicast(PAYLOAD_SIZE);
                }
            });

            // The sender waits for room in its full window.
            await().atMost(BLOCK_TIMEOUT).untilAsserted(() ->
                    assertThat(sender.query(MULTICAST_BLOCKINGS))
                            .as("NAKACK4 blockings of %s", sender)
                            .isGreaterThan(blockingsBefore));
            assertThat(sending)
                    .as("multicasts of %s while %s is paused", sender, receiver)
                    .isNotDone();
        } finally {
            receiver.resume();
        }

        // The receiver catches up and acknowledges.
        // The sender's window frees room, and it sends the rest.
        assertThat(sending)
                .as("multicasts of %s after %s resumed", sender, receiver)
                .succeedsWithin(DELIVERY_TIMEOUT);
        await().atMost(DELIVERY_TIMEOUT).untilAsserted(() ->
                assertThat(receiver.received(sender.index()))
                        .as("messages %s received from %s", receiver, sender)
                        .isEqualTo(receivedBefore + MESSAGES));
    }

    /**
     * Verifies that a unicast sender blocks on a full window, and proceeds once a slow receiver acknowledges.
     * <p>
     * {@code UNICAST4} keeps a send window per destination, so only the window to the paused receiver fills. The
     * sender blocks on it. Once the receiver resumes, it delivers and acknowledges every message, and the sender sends
     * the rest.
     * </p>
     *
     * @param senderIndex the index of the sender, the other node receives.
     * @param cluster     the cluster with one node on each version.
     * @throws AssertionError            if the sender finished while the receiver was paused.
     * @throws ConditionTimeoutException if the sender does not block, or the receiver does not get every message in
     *                                   time.
     */
    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void testUnicastSenderBlocksOnFullWindow(int senderIndex, JGroupsClusterDriver cluster) {
        JGroupsNodeDriver sender = cluster.node(senderIndex);
        JGroupsNodeDriver receiver = cluster.node(1 - senderIndex);

        // The cluster lives through every test, so all counts are compared with their values before.
        long receivedBefore = receiver.received(sender.index());
        long blockingsBefore = sender.query(UNICAST_BLOCKINGS);

        // Freeze the receiver.
        // It neither delivers nor acknowledges.
        receiver.pause();
        CompletableFuture<Void> sending;
        try {
            // The sends block once the window is full, so they run on another thread.
            sending = CompletableFuture.runAsync(() -> {
                for (int i = 0; i < MESSAGES; i++) {
                    sender.send(receiver.index(), PAYLOAD_SIZE);
                }
            });

            // The sender waits for room in its full window.
            await().atMost(BLOCK_TIMEOUT).untilAsserted(() ->
                    assertThat(sender.query(UNICAST_BLOCKINGS))
                            .as("UNICAST4 blockings of %s", sender)
                            .isGreaterThan(blockingsBefore));
            assertThat(sending)
                    .as("unicasts of %s while %s is paused", sender, receiver)
                    .isNotDone();
        } finally {
            receiver.resume();
        }

        // The receiver catches up and acknowledges.
        // The sender's window frees room, and it sends the rest.
        assertThat(sending)
                .as("unicasts of %s after %s resumed", sender, receiver)
                .succeedsWithin(DELIVERY_TIMEOUT);
        await().atMost(DELIVERY_TIMEOUT).untilAsserted(() ->
                assertThat(receiver.received(sender.index()))
                        .as("messages %s received from %s", receiver, sender)
                        .isEqualTo(receivedBefore + MESSAGES));
    }
}
