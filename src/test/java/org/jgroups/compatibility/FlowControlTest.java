package org.jgroups.compatibility;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import org.jgroups.compatibility.internal.EnabledIfProtocol;
import org.jgroups.compatibility.internal.JGroupsClusterExtension;
import org.jgroups.compatibility.internal.dataset.Transfer;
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
import org.junit.jupiter.params.provider.EnumSource;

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
 * {@code FRAG2} sits above {@code MFC} and {@code UFC}, so every fragment spends credits on its own. A fragmented
 * {@link Transfer} has a payload larger than all the credits, so the sender runs out of credits in the middle of a
 * message. The receiver then holds part of a message until the sender gets credits again.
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
@EnabledIfProtocol({MFC.class, UFC.class})
final class FlowControlTest {

    // Small enough that a few messages spend all credits.
    // Smaller than the payload of a fragmented transfer, so the sender always blocks in the middle of such a message.
    private static final String MAX_CREDITS = "20K";
    // A blocked sender asks for credits after this long.
    private static final String MAX_BLOCK_TIME = "500ms";
    // A fragment larger than the credits is never sent.
    // Fragments below the 8000 bytes at which receivers replenish also avoid the blockings of JGRP-1659.
    private static final int FRAGMENT_SIZE = 4_000;
    // Well past the credits, so the sender blocks while the receiver is paused.
    private static final int MESSAGES = 50;
    // Receives every multicast and is never paused.
    private static final int BYSTANDER = 2;
    private static final Duration BLOCK_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration DELIVERY_TIMEOUT = Duration.ofSeconds(15);
    private static final JGroupsQuery<Long> MULTICAST_BLOCKINGS = ProtocolAttribute.number("number_of_blockings", "MFC");
    private static final JGroupsQuery<Long> MULTICAST_CREDIT_REQUESTS_SENT = ProtocolAttribute.number("num_credit_requests_sent", "MFC");
    private static final JGroupsQuery<Long> MULTICAST_CREDIT_REQUESTS_RECEIVED = ProtocolAttribute.number("num_credit_requests_received", "MFC");
    private static final JGroupsQuery<Long> MULTICAST_CREDIT_RESPONSES_SENT = ProtocolAttribute.number("num_credit_responses_sent", "MFC");
    private static final JGroupsQuery<Long> UNICAST_BLOCKINGS = ProtocolAttribute.number("number_of_blockings", "UFC");
    private static final JGroupsQuery<Long> UNICAST_CREDIT_REQUESTS_SENT = ProtocolAttribute.number("num_credit_requests_sent", "UFC");
    private static final JGroupsQuery<Long> UNICAST_CREDIT_REQUESTS_RECEIVED = ProtocolAttribute.number("num_credit_requests_received", "UFC");
    private static final JGroupsQuery<Long> FRAGMENTS_RECEIVED = ProtocolAttribute.number("number_of_received_fragments", "FRAG2");

    @RegisterExtension
    static final JGroupsClusterExtension CLUSTER = new JGroupsClusterExtension(() ->
            JGroupsClusterBuilder.configuration(JGroupsConfiguration.asDefault(JGroupsConfiguration.DEFAULT_STACK)
                            .property("jgroups.mfc.max_credits", MAX_CREDITS)
                            .property("jgroups.mfc.max_block_time", MAX_BLOCK_TIME)
                            .property("jgroups.ufc.max_credits", MAX_CREDITS)
                            .property("jgroups.ufc.max_block_time", MAX_BLOCK_TIME)
                            .property("jgroups.frag2.frag_size", String.valueOf(FRAGMENT_SIZE)))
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
     * Verifies that a multicast sender blocks on a slow receiver, asks it for credits, and proceeds once it catches up.
     * <p>
     * The receiver is paused, so it delivers nothing and sends no credits. The sender spends its credits, blocks and
     * sends {@code CREDIT_REQUEST} after each {@code max_block_time}. Once the receiver resumes, it delivers every
     * message, answers the credit requests, and the sender sends the rest.
     * </p>
     * <p>
     * {@code MFC} sends a multicast only while every member has credits for it, so the one slow member blocks the
     * sender even though the bystander keeps up. The bystander gets every multicast all the same.
     * </p>
     * <p>
     * The test does not check which members the sender asks for credits. A blocked sender asks every member whose
     * credits are below {@code min_credits}, itself included, and the bystander is below them whenever its
     * {@code REPLENISH} is on its way, so whether it is asked depends on timing alone. Whoever was asked, every
     * request the sender sent must reach its target and be read there as a credit request, so the requests the three
     * nodes received add up to those the sender sent.
     * </p>
     *
     * @param transfer the sender, the receiver and the payload size.
     * @param cluster  the cluster with the two transfer nodes and the bystander.
     * @throws AssertionError            if the sender finished while the receiver was paused, or did not block.
     * @throws ConditionTimeoutException if the sender asks for no credits, the receiver does not get every message,
     *                                   fragment and credit request in time, the bystander sends no credits, or the
     *                                   requests received do not add up to the requests sent.
     */
    @ParameterizedTest
    @EnumSource(Transfer.class)
    void testMulticastSenderBlocksOnSlowReceiver(Transfer transfer, JGroupsClusterDriver cluster) {
        JGroupsNodeDriver sender = transfer.sender(cluster);
        JGroupsNodeDriver receiver = transfer.receiver(cluster);
        int payloadSize = transfer.payloadSize();

        // The cluster lives through every test, so all counts are compared with their values before.
        long receivedBefore = receiver.received(sender.index());
        long fragmentsBefore = receiver.query(FRAGMENTS_RECEIVED);
        long blockingsBefore = sender.query(MULTICAST_BLOCKINGS);
        long requestsSentBefore = sender.query(MULTICAST_CREDIT_REQUESTS_SENT);
        long requestsReceivedBefore = receiver.query(MULTICAST_CREDIT_REQUESTS_RECEIVED);
        long senderRequestsReceivedBefore = sender.query(MULTICAST_CREDIT_REQUESTS_RECEIVED);
        JGroupsNodeDriver bystander = cluster.node(BYSTANDER);
        long bystanderReceivedBefore = bystander.received(sender.index());
        long bystanderRequestsBefore = bystander.query(MULTICAST_CREDIT_REQUESTS_RECEIVED);
        long bystanderCreditsSentBefore = bystander.query(MULTICAST_CREDIT_RESPONSES_SENT);

        // Freeze the receiver.
        // It neither delivers nor sends credits.
        receiver.pause();
        CompletableFuture<Void> sending;
        try {
            // The sends block once the credits are spent, so they run on another thread.
            sending = CompletableFuture.runAsync(() -> {
                for (int i = 0; i < MESSAGES; i++) {
                    sender.multicast(payloadSize);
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
            assertThat(receiver.query(FRAGMENTS_RECEIVED))
                    .as("FRAG2 fragments %s received", receiver)
                    .isEqualTo(fragmentsBefore + (long) transfer.fragments(FRAGMENT_SIZE) * MESSAGES);
            assertThat(bystander.received(sender.index()))
                    .as("messages %s received from %s", bystander, sender)
                    .isEqualTo(bystanderReceivedBefore + MESSAGES);
            // The bystander receives many times its credits, so it must give the sender credits back.
            assertThat(bystander.query(MULTICAST_CREDIT_RESPONSES_SENT))
                    .as("MFC credits sent by %s", bystander)
                    .isGreaterThan(bystanderCreditsSentBefore);
            // The sends are done, so the sender sends no more requests, and each one it sent arrives at its target.
            long requestsReceived = (receiver.query(MULTICAST_CREDIT_REQUESTS_RECEIVED) - requestsReceivedBefore)
                    + (bystander.query(MULTICAST_CREDIT_REQUESTS_RECEIVED) - bystanderRequestsBefore)
                    + (sender.query(MULTICAST_CREDIT_REQUESTS_RECEIVED) - senderRequestsReceivedBefore);
            assertThat(requestsReceived)
                    .as("MFC credit requests received by %s, %s and %s", receiver, bystander, sender)
                    .isEqualTo(sender.query(MULTICAST_CREDIT_REQUESTS_SENT) - requestsSentBefore);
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
     * @param transfer the sender, the receiver and the payload size.
     * @param cluster  the cluster with one node on each version.
     * @throws AssertionError            if the sender finished while the receiver was paused, or did not block.
     * @throws ConditionTimeoutException if the sender asks for no credits, or the receiver does not get every message,
     *                                   fragment and credit request in time.
     */
    @ParameterizedTest
    @EnumSource(Transfer.class)
    void testUnicastSenderBlocksOnSlowReceiver(Transfer transfer, JGroupsClusterDriver cluster) {
        JGroupsNodeDriver sender = transfer.sender(cluster);
        JGroupsNodeDriver receiver = transfer.receiver(cluster);
        int payloadSize = transfer.payloadSize();

        // The cluster lives through every test, so all counts are compared with their values before.
        long receivedBefore = receiver.received(sender.index());
        long fragmentsBefore = receiver.query(FRAGMENTS_RECEIVED);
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
                    sender.send(receiver.index(), payloadSize);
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
            assertThat(receiver.query(FRAGMENTS_RECEIVED))
                    .as("FRAG2 fragments %s received", receiver)
                    .isEqualTo(fragmentsBefore + (long) transfer.fragments(FRAGMENT_SIZE) * MESSAGES);
        });
        assertThat(sender.query(UNICAST_BLOCKINGS))
                .as("UFC blockings of %s", sender)
                .isGreaterThan(blockingsBefore);
    }
}
