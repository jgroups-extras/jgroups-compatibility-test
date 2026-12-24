package org.jgroups.compatibility;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import org.jgroups.compatibility.internal.JGroupsClusterExtension;
import org.jgroups.compatibility.operations.Drop;
import org.jgroups.compatibility.queries.ProtocolAttribute;

import java.time.Duration;
import java.util.Arrays;
import java.util.stream.Stream;

import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Verifies that messages lost between nodes on different JGroups versions are retransmitted.
 * <p>
 * The cluster has one node on the version given by {@code -Djgroups.cluster.from} and one on the version given by
 * {@code -Djgroups.cluster.to}. The receiver loses messages right above its transport, as if the network had dropped
 * them, so only the reliability protocols can bring them back. Their retransmission requests and responses then cross
 * the version boundary, and a node that cannot read them never receives the lost message.
 * </p>
 * <p>
 * The test runs on the selected stack and reads the counters of whichever reliability protocols it holds, such as
 * {@code NAKACK2} or {@code NAKACK4}. The cluster is shared by every test method, so the assertions compare counters
 * and message counts with their values at the start of the method.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
final class RetransmissionTest {

    private static final int SMALL_PAYLOAD = 1_000;
    private static final int MESSAGES_BEFORE_LOSS = 5;
    // Every other message is dropped from here on, starting with the first, so lost and delivered messages alternate
    private static final int DROPPED = 5;
    private static final int MESSAGES_AFTER_LOSS = 2 * DROPPED;
    private static final Duration RETRANSMISSION_TIMEOUT = Duration.ofSeconds(10);

    @RegisterExtension
    static final JGroupsClusterExtension CLUSTER = new JGroupsClusterExtension(() ->
            JGroupsClusterBuilder.configuration(JGroupsConfiguration.asDefault("stacks/tcp.xml"))
                    .version(JGroupsVersion.from())
                    .size(1)
                    .build());

    /**
     * Adds a node on the newer version to the cluster, which then holds one node on each version.
     *
     * @param cluster the cluster started on the older release, with one node.
     * @throws IllegalStateException if the newer node does not start or join in time.
     */
    @BeforeAll
    static void addNewerNode(JGroupsClusterDriver cluster) {
        cluster.add(JGroupsVersion.to()).start();
    }

    /**
     * Stops dropping messages on every node, so a test that failed before its rule was used leaves no rule behind.
     *
     * @param cluster the cluster shared by the test methods.
     * @throws IllegalStateException if a running node fails to clear its rules.
     */
    @AfterEach
    void clearDrops(JGroupsClusterDriver cluster) {
        for (int i = 0; i < cluster.size(); i++) {
            JGroupsNodeDriver node = cluster.node(i);
            if (node.isRunning())
                node.execute(Drop.clear());
        }
    }

    /**
     * Returns every combination of direction and messaging the retransmission tests run with.
     *
     * @return the arguments, a {@link Direction} followed by a {@link Messaging}.
     */
    static Stream<Arguments> directionsAndMessaging() {
        return Arrays.stream(Direction.values())
                .flatMap(direction -> Arrays.stream(Messaging.values())
                        .map(messaging -> Arguments.of(direction, messaging)));
    }

    /**
     * Verifies that messages lost in alternation with delivered ones are retransmitted and delivered in order.
     * <p>
     * Each lost message leaves a gap that the next delivered message reveals, so the receiver asks the sender for the
     * missing ones. The receiver's retransmission requests and the sender's requests received and responses sent must
     * all grow. Messages are sent without the OOB flag, so the receiver must deliver them in the order they were sent,
     * also when the retransmitted messages arrive after the ones sent later.
     * </p>
     *
     * @param direction which node sends and which receives.
     * @param messaging whether the messages are multicasts or unicasts.
     * @param cluster   the cluster with one node on each version.
     * @throws AssertionError            if the dropped messages were not the test's, or a counter did not grow.
     * @throws ConditionTimeoutException if the receiver does not get every message exactly once and in order in time.
     */
    @ParameterizedTest
    @MethodSource("directionsAndMessaging")
    void testAlternatingLossIsRetransmittedInOrder(Direction direction, Messaging messaging, JGroupsClusterDriver cluster) {
        // Varies which node send and which node receive the messages to trigger retransmission.
        JGroupsNodeDriver sender = cluster.node(direction.sender);
        JGroupsNodeDriver receiver = cluster.node(direction.receiver);

        // Query the attributes and existing values before the messages are dropped.
        long receivedBefore = receiver.received(sender.index());
        long droppedBefore = receiver.execute(Drop.dropped());
        long requestsSentBefore = receiver.query(messaging.attribute("xmit_reqs_sent"));
        long requestsReceivedBefore = sender.query(messaging.attribute("xmit_reqs_received"));
        long responsesSentBefore = sender.query(messaging.attribute("xmit_rsps_sent"));

        // Confirm messages are sent and delivered reliably.
        messaging.send(sender, receiver, MESSAGES_BEFORE_LOSS);
        awaitReceived(receiver, sender, receivedBefore + MESSAGES_BEFORE_LOSS);

        // Mark the receiving node to drop every other message, starting with the next one.
        receiver.execute(Drop.up(DROPPED, 2));

        // Send messages, half of which are dropped.
        messaging.send(sender, receiver, MESSAGES_AFTER_LOSS);

        // Ensure that every message is eventually received, in the order it was sent.
        // This should be done by retransmission.
        awaitReceived(receiver, sender, receivedBefore + MESSAGES_BEFORE_LOSS + MESSAGES_AFTER_LOSS);

        // Now we confirm the messages were indeed dropped.
        assertThat(receiver.execute(Drop.dropped()))
                .as("messages dropped by %s", receiver)
                .isEqualTo(droppedBefore + DROPPED);
        assertThat(receiver.query(messaging.attribute("xmit_reqs_sent")))
                .as("retransmission requests sent by %s", receiver)
                .isGreaterThan(requestsSentBefore);
        assertThat(sender.query(messaging.attribute("xmit_reqs_received")))
                .as("retransmission requests received by %s", sender)
                .isGreaterThan(requestsReceivedBefore);
        assertThat(sender.query(messaging.attribute("xmit_rsps_sent")))
                .as("retransmission responses sent by %s", sender)
                .isGreaterThan(responsesSentBefore);
    }

    /**
     * Verifies that a lost multicast is retransmitted when no later multicast reveals the gap.
     * <p>
     * The receiver cannot notice the loss from the messages it gets. The sender multicasts the highest number it sent,
     * the receiver compares it with what it delivered and asks for the missing message. The receiver's retransmission
     * requests must grow, and so must the sender's requests received and responses sent.
     * </p>
     *
     * @param direction which node sends and which receives.
     * @param cluster   the cluster with one node on each version.
     * @throws AssertionError            if the dropped message was not the test's, or a counter did not grow.
     * @throws ConditionTimeoutException if the receiver does not get every message exactly once and in order in time.
     */
    @ParameterizedTest
    @EnumSource(Direction.class)
    void testLostLastMulticastIsRetransmitted(Direction direction, JGroupsClusterDriver cluster) {
        JGroupsNodeDriver sender = cluster.node(direction.sender);
        JGroupsNodeDriver receiver = cluster.node(direction.receiver);
        Messaging messaging = Messaging.MULTICAST;

        long receivedBefore = receiver.received(sender.index());
        long droppedBefore = receiver.execute(Drop.dropped());
        long requestsSentBefore = receiver.query(messaging.attribute("xmit_reqs_sent"));
        long requestsReceivedBefore = sender.query(messaging.attribute("xmit_reqs_received"));
        long responsesSentBefore = sender.query(messaging.attribute("xmit_rsps_sent"));

        messaging.send(sender, receiver, MESSAGES_BEFORE_LOSS);
        awaitReceived(receiver, sender, receivedBefore + MESSAGES_BEFORE_LOSS);

        // The message after the rule is the last one sent, so nothing behind it reveals the loss.
        receiver.execute(Drop.up(1));
        messaging.send(sender, receiver, 1);
        awaitReceived(receiver, sender, receivedBefore + MESSAGES_BEFORE_LOSS + 1);

        assertThat(receiver.execute(Drop.dropped()))
                .as("messages dropped by %s", receiver)
                .isEqualTo(droppedBefore + 1);
        assertThat(receiver.query(messaging.attribute("xmit_reqs_sent")))
                .as("retransmission requests sent by %s", receiver)
                .isGreaterThan(requestsSentBefore);
        assertThat(sender.query(messaging.attribute("xmit_reqs_received")))
                .as("retransmission requests received by %s", sender)
                .isGreaterThan(requestsReceivedBefore);
        assertThat(sender.query(messaging.attribute("xmit_rsps_sent")))
                .as("retransmission responses sent by %s", sender)
                .isGreaterThan(responsesSentBefore);
    }

    /**
     * Verifies that a lost unicast is retransmitted when no later unicast reveals the gap.
     * <p>
     * The receiver cannot notice the loss and never acknowledges the message, so the sender retransmits it on its own.
     * The sender's retransmissions must grow, without the receiver asking for anything.
     * </p>
     *
     * @param direction which node sends and which receives.
     * @param cluster   the cluster with one node on each version.
     * @throws AssertionError            if the dropped message was not the test's, or the sender did not retransmit.
     * @throws ConditionTimeoutException if the receiver does not get every message exactly once and in order in time.
     */
    @ParameterizedTest
    @EnumSource(Direction.class)
    void testLostLastUnicastIsRetransmitted(Direction direction, JGroupsClusterDriver cluster) {
        JGroupsNodeDriver sender = cluster.node(direction.sender);
        JGroupsNodeDriver receiver = cluster.node(direction.receiver);
        Messaging messaging = Messaging.UNICAST;

        long receivedBefore = receiver.received(sender.index());
        long droppedBefore = receiver.execute(Drop.dropped());
        long retransmissionsBefore = sender.query(messaging.attribute("num_xmits"));

        messaging.send(sender, receiver, MESSAGES_BEFORE_LOSS);
        awaitReceived(receiver, sender, receivedBefore + MESSAGES_BEFORE_LOSS);

        // The message after the rule is the last one sent, so nothing behind it reveals the loss.
        receiver.execute(Drop.up(1));
        messaging.send(sender, receiver, 1);
        awaitReceived(receiver, sender, receivedBefore + MESSAGES_BEFORE_LOSS + 1);

        assertThat(receiver.execute(Drop.dropped()))
                .as("messages dropped by %s", receiver)
                .isEqualTo(droppedBefore + 1);
        assertThat(sender.query(messaging.attribute("num_xmits")))
                .as("messages retransmitted by %s", sender)
                .isGreaterThan(retransmissionsBefore);
    }

    /**
     * Waits until a node has received exactly the given number of messages from another, intact and in order.
     * <p>
     * The receiver stops counting a stream at its first message that is corrupt, duplicated or out of order, so any
     * of those keeps the count below the expected value until the timeout.
     * </p>
     *
     * @param receiver the node that receives.
     * @param sender   the node that sends.
     * @param expected the number of messages the receiver must have received from the sender.
     * @throws ConditionTimeoutException if the count is not reached in time.
     */
    private static void awaitReceived(JGroupsNodeDriver receiver, JGroupsNodeDriver sender, long expected) {
        await().atMost(RETRANSMISSION_TIMEOUT).untilAsserted(() ->
                assertThat(receiver.received(sender.index()))
                        .as("messages %s received from %s", receiver, sender)
                        .isEqualTo(expected));
    }

    /**
     * Which node sends and which receives the messages of a test.
     * <p>
     * The node with index 0 runs the older version, the node with index 1 the newer.
     * </p>
     */
    enum Direction {
        OLD_TO_NEW(0, 1),
        NEW_TO_OLD(1, 0);

        private final int sender;
        private final int receiver;

        /**
         * Creates a direction between two nodes.
         *
         * @param sender   the index of the sending node.
         * @param receiver the index of the receiving node.
         */
        Direction(int sender, int receiver) {
            this.sender = sender;
            this.receiver = receiver;
        }
    }

    /**
     * How the messages of a test are sent, and which protocols make them reliable.
     * <p>
     * Each constant names the protocol of every stack in {@code stacks/} that retransmits its messages, so a test reads
     * the same counters on any stack.
     * </p>
     */
    enum Messaging {
        MULTICAST("NAKACK2", "NAKACK4"),
        UNICAST("UNICAST3", "UNICAST4");

        private final String[] protocols;

        /**
         * Creates a messaging mode retransmitted by one of the given protocols.
         *
         * @param protocols the simple names of the protocols that make these messages reliable.
         */
        Messaging(String... protocols) {
            this.protocols = protocols;
        }

        /**
         * Sends small messages from one node to another.
         * <p>
         * A multicast also reaches the sender itself, which does not change what the receiver gets.
         * </p>
         *
         * @param sender   the node that sends.
         * @param receiver the node the messages are meant for.
         * @param messages how many messages to send.
         * @throws IllegalStateException if a node is not running or a message cannot be sent.
         */
        void send(JGroupsNodeDriver sender, JGroupsNodeDriver receiver, int messages) {
            for (int i = 0; i < messages; i++) {
                switch (this) {
                    case MULTICAST -> sender.multicast(SMALL_PAYLOAD);
                    case UNICAST -> sender.send(receiver.index(), SMALL_PAYLOAD);
                }
            }
        }

        /**
         * Returns the query reading an attribute of the stack's protocol for these messages.
         *
         * @param attribute the name of a numeric attribute that every protocol of this mode exposes.
         * @return the query.
         */
        JGroupsQuery<Long> attribute(String attribute) {
            return ProtocolAttribute.number(attribute, protocols);
        }
    }
}
