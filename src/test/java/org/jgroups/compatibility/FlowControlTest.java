package org.jgroups.compatibility;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import org.jgroups.compatibility.internal.EnabledIfProtocol;
import org.jgroups.compatibility.internal.JGroupsClusterExtension;
import org.jgroups.compatibility.queries.ProtocolAttribute;
import org.jgroups.protocols.MFC;
import org.jgroups.protocols.UFC;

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
 * Verifies that the credit-based flow control of {@code MFC} and {@code UFC} works between JGroups versions.
 * <p>
 * A sender spends credits on every message, and a receiver gives them back with {@code REPLENISH} once it delivered
 * enough. A sender without credits blocks. After {@code max_block_time} without credits, it sends
 * {@code CREDIT_REQUEST}, which the receiver answers with {@code REPLENISH}.
 * </p>
 * <p>
 * Over loopback, credits come back faster than the harness sends, so load alone blocks a sender only by chance. The
 * tests pause the receiver instead, like a consumer that cannot keep up. The sender then runs out of credits for
 * sure, and asks for more until the receiver resumes.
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
@EnabledIfProtocol({MFC.class, UFC.class})
final class FlowControlTest {

    // Small enough that a few messages spend all credits.
    private static final String MAX_CREDITS = "20K";
    // A blocked sender asks for credits after this long.
    private static final String MAX_BLOCK_TIME = "500ms";
    private static final int PAYLOAD_SIZE = 1_000;
    // Well past the credits, so the sender blocks while the receiver is paused.
    private static final int MESSAGES = 50;
    private static final Duration BLOCK_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration DELIVERY_TIMEOUT = Duration.ofSeconds(15);
    private static final JGroupsQuery<Long> MULTICAST_BLOCKINGS = ProtocolAttribute.number("number_of_blockings", "MFC");
    private static final JGroupsQuery<Long> MULTICAST_CREDIT_REQUESTS_SENT = ProtocolAttribute.number("num_credit_requests_sent", "MFC");
    private static final JGroupsQuery<Long> MULTICAST_CREDIT_REQUESTS_RECEIVED = ProtocolAttribute.number("num_credit_requests_received", "MFC");
    private static final JGroupsQuery<Long> UNICAST_BLOCKINGS = ProtocolAttribute.number("number_of_blockings", "UFC");
    private static final JGroupsQuery<Long> UNICAST_CREDIT_REQUESTS_SENT = ProtocolAttribute.number("num_credit_requests_sent", "UFC");
    private static final JGroupsQuery<Long> UNICAST_CREDIT_REQUESTS_RECEIVED = ProtocolAttribute.number("num_credit_requests_received", "UFC");

    @RegisterExtension
    static final JGroupsClusterExtension CLUSTER = new JGroupsClusterExtension(() ->
            JGroupsClusterBuilder.configuration(JGroupsConfiguration.asDefault(JGroupsConfiguration.DEFAULT_STACK)
                            .property("jgroups.mfc.max_credits", MAX_CREDITS)
                            .property("jgroups.mfc.max_block_time", MAX_BLOCK_TIME)
                            .property("jgroups.ufc.max_credits", MAX_CREDITS)
                            .property("jgroups.ufc.max_block_time", MAX_BLOCK_TIME))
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
     * Verifies that a multicast sender blocks on a slow receiver, asks it for credits, and proceeds once it catches up.
     * <p>
     * The receiver is paused, so it delivers nothing and sends no credits. The sender spends its credits, blocks and
     * sends {@code CREDIT_REQUEST} after each {@code max_block_time}. Once the receiver resumes, it delivers every
     * message, answers the credit requests, and the sender sends the rest.
     * </p>
     *
     * @param senderIndex the index of the sender, the other node receives.
     * @param cluster     the cluster with one node on each version.
     * @throws AssertionError            if the sender finished while the receiver was paused, or did not block.
     * @throws ConditionTimeoutException if the sender asks for no credits, or the receiver does not get every message
     *                                   and credit request in time.
     */
    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void testMulticastSenderBlocksOnSlowReceiver(int senderIndex, JGroupsClusterDriver cluster) {
        JGroupsNodeDriver sender = cluster.node(senderIndex);
        JGroupsNodeDriver receiver = cluster.node(1 - senderIndex);

        // The cluster lives through every test, so all counts are compared with their values before.
        long receivedBefore = receiver.received(sender.index());
        long blockingsBefore = sender.query(MULTICAST_BLOCKINGS);
        long requestsSentBefore = sender.query(MULTICAST_CREDIT_REQUESTS_SENT);
        long requestsReceivedBefore = receiver.query(MULTICAST_CREDIT_REQUESTS_RECEIVED);

        // Freeze the receiver.
        // It neither delivers nor sends credits.
        receiver.pause();
        CompletableFuture<Void> sending;
        try {
            // The sends block once the credits are spent, so they run on another thread.
            sending = CompletableFuture.runAsync(() -> {
                for (int i = 0; i < MESSAGES; i++) {
                    sender.multicast(PAYLOAD_SIZE);
                }
            });

            // The blocked sender asks the paused receiver for credits.
            await().atMost(BLOCK_TIMEOUT).untilAsserted(() ->
                    assertThat(sender.query(MULTICAST_CREDIT_REQUESTS_SENT))
                            .as("MFC credit requests sent by %s", sender)
                            .isGreaterThan(requestsSentBefore));
            assertThat(sending)
                    .as("multicasts of %s while %s is paused", sender, receiver)
                    .isNotDone();
        } finally {
            receiver.resume();
        }

        // The receiver catches up and answers.
        // The sender gets its credits back and sends the rest.
        assertThat(sending)
                .as("multicasts of %s after %s resumed", sender, receiver)
                .succeedsWithin(DELIVERY_TIMEOUT);
        await().atMost(DELIVERY_TIMEOUT).untilAsserted(() -> {
            assertThat(receiver.received(sender.index()))
                    .as("messages %s received from %s", receiver, sender)
                    .isEqualTo(receivedBefore + MESSAGES);
            assertThat(receiver.query(MULTICAST_CREDIT_REQUESTS_RECEIVED))
                    .as("MFC credit requests received by %s", receiver)
                    .isGreaterThan(requestsReceivedBefore);
        });
        assertThat(sender.query(MULTICAST_BLOCKINGS))
                .as("MFC blockings of %s", sender)
                .isGreaterThan(blockingsBefore);
    }

    /**
     * Verifies that a unicast sender blocks on a slow receiver, asks it for credits, and proceeds once it catches up.
     * <p>
     * {@code UFC} keeps credits per destination, so only the paused receiver's credits run out. The sender blocks and
     * sends {@code CREDIT_REQUEST} after each {@code max_block_time}. Once the receiver resumes, it delivers every
     * message, answers the credit requests, and the sender sends the rest.
     * </p>
     *
     * @param senderIndex the index of the sender, the other node receives.
     * @param cluster     the cluster with one node on each version.
     * @throws AssertionError            if the sender finished while the receiver was paused, or did not block.
     * @throws ConditionTimeoutException if the sender asks for no credits, or the receiver does not get every message
     *                                   and credit request in time.
     */
    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void testUnicastSenderBlocksOnSlowReceiver(int senderIndex, JGroupsClusterDriver cluster) {
        JGroupsNodeDriver sender = cluster.node(senderIndex);
        JGroupsNodeDriver receiver = cluster.node(1 - senderIndex);

        // The cluster lives through every test, so all counts are compared with their values before.
        long receivedBefore = receiver.received(sender.index());
        long blockingsBefore = sender.query(UNICAST_BLOCKINGS);
        long requestsSentBefore = sender.query(UNICAST_CREDIT_REQUESTS_SENT);
        long requestsReceivedBefore = receiver.query(UNICAST_CREDIT_REQUESTS_RECEIVED);

        // Freeze the receiver.
        // It neither delivers nor sends credits.
        receiver.pause();
        CompletableFuture<Void> sending;
        try {
            // The sends block once the credits are spent, so they run on another thread.
            sending = CompletableFuture.runAsync(() -> {
                for (int i = 0; i < MESSAGES; i++) {
                    sender.send(receiver.index(), PAYLOAD_SIZE);
                }
            });

            // The blocked sender asks the paused receiver for credits.
            await().atMost(BLOCK_TIMEOUT).untilAsserted(() ->
                    assertThat(sender.query(UNICAST_CREDIT_REQUESTS_SENT))
                            .as("UFC credit requests sent by %s", sender)
                            .isGreaterThan(requestsSentBefore));
            assertThat(sending)
                    .as("unicasts of %s while %s is paused", sender, receiver)
                    .isNotDone();
        } finally {
            receiver.resume();
        }

        // The receiver catches up and answers.
        // The sender gets its credits back and sends the rest.
        assertThat(sending)
                .as("unicasts of %s after %s resumed", sender, receiver)
                .succeedsWithin(DELIVERY_TIMEOUT);
        await().atMost(DELIVERY_TIMEOUT).untilAsserted(() -> {
            assertThat(receiver.received(sender.index()))
                    .as("messages %s received from %s", receiver, sender)
                    .isEqualTo(receivedBefore + MESSAGES);
            assertThat(receiver.query(UNICAST_CREDIT_REQUESTS_RECEIVED))
                    .as("UFC credit requests received by %s", receiver)
                    .isGreaterThan(requestsReceivedBefore);
        });
        assertThat(sender.query(UNICAST_BLOCKINGS))
                .as("UFC blockings of %s", sender)
                .isGreaterThan(blockingsBefore);
    }
}
