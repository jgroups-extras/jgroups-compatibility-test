package org.jgroups.compatibility.operations;

import org.jgroups.Address;
import org.jgroups.Message;
import org.jgroups.compatibility.HarnessPayload;
import org.jgroups.compatibility.JGroupsNodeContext;
import org.jgroups.compatibility.JGroupsNodeDriver;
import org.jgroups.compatibility.JGroupsOperation;
import org.jgroups.conf.ClassConfigurator;
import org.jgroups.stack.Protocol;
import org.jgroups.stack.ProtocolStack;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;

/**
 * Operations that drop messages on a node, as if the network had lost them.
 *
 * <p>
 * Messages are dropped right above the transport, by JGroups' {@code DROP} protocol, so every other protocol of the
 * stack sees the loss. Reliable protocols such as {@code NAKACK2} and {@code UNICAST3} retransmit what they lost,
 * while a message sent without reliability is lost for good. Rules add up until {@link #clear()} removes them all.
 * </p>
 *
 * <p>
 * A rule on the way up drops messages the node receives. A rule on the way down drops messages before they leave the
 * node, which includes the copy of a multicast the node delivers to itself.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
public final class Drop {

    private Drop() { }

    /**
     * Returns an operation that drops every message the node receives from the given nodes.
     * <p>
     * The node no longer hears from them, as if the network between them had failed, so its failure detection
     * suspects them. A rule on each side, naming the nodes of the other side, splits the cluster into two partitions.
     * </p>
     * <p>
     * The rule matches the senders as they are when it is added. A sender that restarts afterwards gets a new address,
     * and the rule no longer matches its messages.
     * </p>
     *
     * @param senders the nodes whose messages are dropped.
     * @return the operation; it fails if the node does not know one of the senders.
     * @throws IllegalArgumentException if {@code senders} is empty.
     */
    public static JGroupsOperation<Void> from(Collection<JGroupsNodeDriver> senders) {
        if (senders.isEmpty())
            throw new IllegalArgumentException("senders must name at least one node");
        return new DropSenders(senders.stream().map(JGroupsNodeDriver::index).toList());
    }

    /**
     * Returns an operation that drops the next harness messages the node receives.
     * <p>
     * Only messages sent through the harness count, never the stack's own messages. A retransmitted copy of a harness
     * message counts as well, so a count larger than the messages sent also drops retransmissions. Payloads above the
     * stack's fragmentation size are fragmented, and only their first fragment counts as a harness message.
     * </p>
     *
     * @param count how many messages to drop.
     * @return the operation.
     * @throws IllegalArgumentException if {@code count} is less than 1.
     */
    public static JGroupsOperation<Void> up(int count) {
        return up(count, 1);
    }

    /**
     * Returns an operation that drops harness messages the node receives, one every {@code interval}.
     * <p>
     * The next harness message is dropped, then {@code interval - 1} pass, then one is dropped again, until
     * {@code count} were dropped. With an interval of 2, lost and delivered messages alternate. The same messages
     * count as for {@link #up(int)}, retransmissions included.
     * </p>
     *
     * @param count    how many messages to drop.
     * @param interval how many harness messages make up each step, the dropped one included.
     * @return the operation.
     * @throws IllegalArgumentException if {@code count} or {@code interval} is less than 1.
     */
    public static JGroupsOperation<Void> up(int count, int interval) {
        return new DropHarnessMessages(requirePositive("count", count), requirePositive("interval", interval), false);
    }

    /**
     * Returns an operation that drops the next harness messages the node sends.
     * <p>
     * The same messages count as for {@link #up(int)}.
     * </p>
     *
     * @param count how many messages to drop.
     * @return the operation.
     * @throws IllegalArgumentException if {@code count} is less than 1.
     */
    public static JGroupsOperation<Void> down(int count) {
        return down(count, 1);
    }

    /**
     * Returns an operation that drops harness messages the node sends, one every {@code interval}.
     * <p>
     * The messages are chosen as for {@link #up(int, int)}.
     * </p>
     *
     * @param count    how many messages to drop.
     * @param interval how many harness messages make up each step, the dropped one included.
     * @return the operation.
     * @throws IllegalArgumentException if {@code count} or {@code interval} is less than 1.
     */
    public static JGroupsOperation<Void> down(int count, int interval) {
        return new DropHarnessMessages(requirePositive("count", count), requirePositive("interval", interval), true);
    }

    /**
     * Returns an operation that drops every message the node receives with the given header type.
     *
     * @param protocol the protocol that owns the header, for example {@code GMS.class}.
     * @param type     the name of the header type's constant, for example {@code "JOIN_RSP"}.
     * @return the operation; it fails if the node's stack does not contain the protocol.
     */
    public static JGroupsOperation<Void> up(Class<? extends Protocol> protocol, String type) {
        return new DropHeaderType(protocol, type, false);
    }

    /**
     * Returns an operation that drops every message the node sends with the given header type.
     *
     * @param protocol the protocol that owns the header.
     * @param type     the name of the header type's constant.
     * @return the operation; it fails if the node's stack does not contain the protocol.
     */
    public static JGroupsOperation<Void> down(Class<? extends Protocol> protocol, String type) {
        return new DropHeaderType(protocol, type, true);
    }

    /**
     * Returns an operation that stops dropping messages on the node.
     *
     * @return the operation; it does nothing on a node without rules.
     */
    public static JGroupsOperation<Void> clear() {
        return new Clear();
    }

    /**
     * Returns an operation that counts the messages the node dropped.
     *
     * @return the operation; its result is the number of messages dropped since the first rule was added.
     */
    public static JGroupsOperation<Long> dropped() {
        return new Dropped();
    }

    /**
     * Returns the count of a rule after checking that it drops at least one message.
     *
     * @param name  the parameter's name, for the error message.
     * @param value the parameter's value.
     * @return the count.
     * @throws IllegalArgumentException if {@code value} is less than 1.
     */
    private static int requirePositive(String name, int value) {
        if (value < 1)
            throw new IllegalArgumentException(name + " must be at least 1, was " + value);
        return value;
    }

    /**
     * Adds a rule that drops the next harness messages in one direction.
     *
     * @param count how many messages to drop.
     * @param down  {@code true} for messages on their way down.
     */
    private record DropHarnessMessages(int count, int interval, boolean down) implements JGroupsOperation<Void> {

        @Override
        public Void apply(JGroupsNodeContext ctx) {
            TransportDrop.insert(ctx.channel().getProtocolStack())
                    .add(down, new NextHarnessMessagesPredicate(count, interval));
            return null;
        }
    }

    /**
     * Adds a rule that drops every message with one header type in one direction.
     *
     * @param protocol the protocol that owns the header.
     * @param type     the name of the header type's constant.
     * @param down     {@code true} for messages on their way down.
     */
    private record DropHeaderType(Class<? extends Protocol> protocol, String type, boolean down) implements JGroupsOperation<Void> {

        @Override
        public Void apply(JGroupsNodeContext ctx) {
            ProtocolStack stack = ctx.channel().getProtocolStack();
            if (stack.findProtocol(protocol) == null)
                throw new IllegalArgumentException(String.format("%s is not in the stack of %s", protocol.getSimpleName(), ctx.channel().getName()));

            TransportDrop.insert(stack)
                    .add(down, new HeaderTypePredicate(ClassConfigurator.getProtocolId(protocol), type));
            return null;
        }
    }

    /**
     * Removes every rule. The drop protocol stays in the stack and lets every message pass.
     */
    private record Clear() implements JGroupsOperation<Void> {

        @Override
        public Void apply(JGroupsNodeContext ctx) {
            TransportDrop.find(ctx.channel().getProtocolStack()).ifPresent(TransportDrop::clear);
            return null;
        }
    }

    /**
     * Returns the messages dropped by the node's drop protocol.
     */
    private record Dropped() implements JGroupsOperation<Long> {

        @Override
        public Long apply(JGroupsNodeContext ctx) {
            return TransportDrop.find(ctx.channel().getProtocolStack())
                    .map(TransportDrop::dropped)
                    .orElse(0L);
        }
    }

    /**
     * Matches harness messages until it has matched a given number of them.
     * <p>
     * Safe to call from several threads at once. Exactly {@code count} messages match in total.
     * </p>
     */
    private static final class NextHarnessMessagesPredicate implements Predicate<Message> {
        private final int count;
        private final int interval;
        private final AtomicLong seen = new AtomicLong();

        /**
         * Creates a rule that matches the next harness messages.
         *
         * @param count    how many messages to match.
         * @param interval how many harness messages make up each step, the matched one included.
         */
        private NextHarnessMessagesPredicate(int count, int interval) {
            this.count = count;
            this.interval = interval;
        }

        /**
         * Returns whether a message is a harness message the rule drops.
         *
         * @param message a message passing through the stack.
         * @return {@code true} if the message must be dropped.
         */
        @Override
        public boolean test(Message message) {
            if (!HarnessPayload.isIntact(message))
                return false;

            // Harness messages are numbered from 0 as they pass.
            // The rule drop numbers [0, interval, 2 * interval] and so on, until `count` are dropped.
            long position = seen.getAndIncrement();
            return position % interval == 0 && position / interval < count;
        }
    }

    /**
     * Adds a rule that drops every message received from some nodes.
     *
     * @param senders the indices of the nodes whose messages are dropped.
     */
    private record DropSenders(List<Integer> senders) implements JGroupsOperation<Void> {

        @Override
        public Void apply(JGroupsNodeContext ctx) {
            // Addresses cannot be serialized, so the nodes travel as indices.
            // The node resolves them against its own view.
            Set<Address> addresses = new HashSet<>();
            for (Integer index : senders) {
                addresses.add(ctx.address(index));
            }

            TransportDrop.insert(ctx.channel().getProtocolStack())
                    .add(false, message -> addresses.contains(message.getSrc()));
            return null;
        }
    }
}
