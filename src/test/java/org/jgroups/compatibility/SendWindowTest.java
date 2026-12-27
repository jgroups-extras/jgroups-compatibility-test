package org.jgroups.compatibility;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import org.jgroups.compatibility.internal.EnabledIfProtocol;
import org.jgroups.compatibility.internal.JGroupsClusterExtension;
import org.jgroups.compatibility.internal.dataset.Transfer;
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
import org.junit.jupiter.params.provider.EnumSource;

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
 * {@code FRAG4} sits above {@code NAKACK4} and {@code UNICAST4}, so every fragment takes a slot of the window. A
 * fragmented {@link Transfer} has more fragments per message than the window has slots, so the window fills in the
 * middle of a message. The receiver then holds part of a message until the sender gets room again.
 * </p>
 * <p>
 * The cluster has three nodes. Index 0 runs the version given by {@code -Djgroups.cluster.from}, index 1 the version
 * given by {@code -Djgroups.cluster.to}, and the two of them send to each other in both directions. Index 2 runs the
 * older version and only receives multicasts, as a member that keeps up while another one is slow. Pausing a process
 * needs Unix signals, so the tests run only on Unix systems.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
@EnabledOnOs({OS.LINUX, OS.MAC})
@EnabledIfProtocol({NAKACK4.class, UNICAST4.class})
final class SendWindowTest {

    // Small enough that a few sends fill the window.
    // Fewer slots than the fragments of a fragmented transfer.
    // So the sender always blocks in the middle of such a message.
    // Receivers then acknowledge every message, because the acknowledgement threshold defaults to a quarter of this.
    private static final String CAPACITY = "4";
    private static final int FRAGMENT_SIZE = 4_000;
    // Well past the window, so the sender blocks while the receiver is paused.
    private static final int MESSAGES = 50;
    // Receives every multicast and is never paused.
    private static final int BYSTANDER = 2;
    private static final Duration BLOCK_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration DELIVERY_TIMEOUT = Duration.ofSeconds(15);
    // Grows when a sender starts to wait for room in its window.
    private static final JGroupsQuery<Long> MULTICAST_BLOCKINGS = ProtocolAttribute.number("num_blockings", "NAKACK4");
    private static final JGroupsQuery<Long> UNICAST_BLOCKINGS = ProtocolAttribute.number("num_blockings", "UNICAST4");
    private static final JGroupsQuery<Long> FRAGMENTS_RECEIVED = ProtocolAttribute.number("number_of_received_fragments", "FRAG4");

    @RegisterExtension
    static final JGroupsClusterExtension CLUSTER = new JGroupsClusterExtension(() ->
            JGroupsClusterBuilder.configuration(JGroupsConfiguration.asDefault(JGroupsConfiguration.DEFAULT_STACK)
                            .property("jgroups.nakack4.capacity", CAPACITY)
                            .property("jgroups.unicast4.capacity", CAPACITY)
                            .property("jgroups.frag4.frag_size", String.valueOf(FRAGMENT_SIZE)))
                    .version(JGroupsVersion.from())
                    .size(1)
                    .build());

    /**
     * Adds and starts a node on the newer version at index 1 and a node on the older version at index 2.
     *
     * @param cluster the cluster started on the older release, with one node.
     */
    @BeforeAll
    static void addNodes(JGroupsClusterDriver cluster) {
        cluster.add(JGroupsVersion.to()).start();
        cluster.add(JGroupsVersion.from()).start();
    }

    /**
     * Verifies that a multicast sender blocks on a full window, and proceeds once a slow receiver acknowledges.
     * <p>
     * The receiver is paused, so it acknowledges nothing. The sender fills its {@code NAKACK4} window and blocks. Once
     * the receiver resumes, it delivers and acknowledges every message, and the sender sends the rest.
     * </p>
     * <p>
     * A message leaves the multicast window only once every member acknowledged it, so the one slow member blocks the
     * sender even though the bystander keeps up. The bystander still receives every message.
     * </p>
     *
     * @param transfer the sender, the receiver and the payload size.
     * @param cluster  the cluster with the two transfer nodes and the bystander.
     * @throws AssertionError            if the sender finished while the receiver was paused.
     * @throws ConditionTimeoutException if the sender does not block, or the receiver does not get every message and
     *                                   fragment in time.
     */
    @ParameterizedTest
    @EnumSource(Transfer.class)
    void testMulticastSenderBlocksOnFullWindow(Transfer transfer, JGroupsClusterDriver cluster) {
        JGroupsNodeDriver sender = transfer.sender(cluster);
        JGroupsNodeDriver receiver = transfer.receiver(cluster);
        JGroupsNodeDriver bystander = cluster.node(BYSTANDER);
        int payloadSize = transfer.payloadSize();

        // The cluster lives through every test, so all counts are compared with their values before.
        long receivedBefore = receiver.received(sender.index());
        long fragmentsBefore = receiver.query(FRAGMENTS_RECEIVED);
        long bystanderReceivedBefore = bystander.received(sender.index());
        long blockingsBefore = sender.query(MULTICAST_BLOCKINGS);

        // Freeze the receiver.
        // It neither delivers nor acknowledges.
        receiver.pause();
        CompletableFuture<Void> sending;
        try {
            // The sends block once the window is full, so they run on another thread.
            sending = CompletableFuture.runAsync(() -> {
                for (int i = 0; i < MESSAGES; i++) {
                    sender.multicast(payloadSize);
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
        await().atMost(DELIVERY_TIMEOUT).untilAsserted(() -> {
            assertThat(receiver.received(sender.index()))
                    .as("messages %s received from %s", receiver, sender)
                    .isEqualTo(receivedBefore + MESSAGES);
            assertThat(receiver.query(FRAGMENTS_RECEIVED))
                    .as("FRAG4 fragments %s received", receiver)
                    .isEqualTo(fragmentsBefore + (long) transfer.fragments(FRAGMENT_SIZE) * MESSAGES);
            assertThat(bystander.received(sender.index()))
                    .as("messages %s received from %s", bystander, sender)
                    .isEqualTo(bystanderReceivedBefore + MESSAGES);
        });
    }

    /**
     * Verifies that a unicast sender blocks on a full window, and proceeds once a slow receiver acknowledges.
     * <p>
     * {@code UNICAST4} keeps a send window per destination, so only the window to the paused receiver fills. The
     * sender blocks on it. Once the receiver resumes, it delivers and acknowledges every message, and the sender sends
     * the rest.
     * </p>
     *
     * @param transfer the sender, the receiver and the payload size.
     * @param cluster  the cluster with one node on each version.
     * @throws AssertionError            if the sender finished while the receiver was paused.
     * @throws ConditionTimeoutException if the sender does not block, or the receiver does not get every message and
     *                                   fragment in time.
     */
    @ParameterizedTest
    @EnumSource(Transfer.class)
    void testUnicastSenderBlocksOnFullWindow(Transfer transfer, JGroupsClusterDriver cluster) {
        JGroupsNodeDriver sender = transfer.sender(cluster);
        JGroupsNodeDriver receiver = transfer.receiver(cluster);
        int payloadSize = transfer.payloadSize();

        // The cluster lives through every test, so all counts are compared with their values before.
        long receivedBefore = receiver.received(sender.index());
        long fragmentsBefore = receiver.query(FRAGMENTS_RECEIVED);
        long blockingsBefore = sender.query(UNICAST_BLOCKINGS);

        // Freeze the receiver.
        // It neither delivers nor acknowledges.
        receiver.pause();
        CompletableFuture<Void> sending;
        try {
            // The sends block once the window is full, so they run on another thread.
            sending = CompletableFuture.runAsync(() -> {
                for (int i = 0; i < MESSAGES; i++) {
                    sender.send(receiver.index(), payloadSize);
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
        await().atMost(DELIVERY_TIMEOUT).untilAsserted(() -> {
            assertThat(receiver.received(sender.index()))
                    .as("messages %s received from %s", receiver, sender)
                    .isEqualTo(receivedBefore + MESSAGES);
            assertThat(receiver.query(FRAGMENTS_RECEIVED))
                    .as("FRAG4 fragments %s received", receiver)
                    .isEqualTo(fragmentsBefore + (long) transfer.fragments(FRAGMENT_SIZE) * MESSAGES);
        });
    }
}
