package org.jgroups.compatibility.operations;

import org.jgroups.Message;
import org.jgroups.protocols.DROP;
import org.jgroups.stack.ProtocolStack;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Predicate;

/**
 * JGroups' {@code DROP} with rules that can change while messages flow.
 *
 * <p>
 * {@code DROP} reads its filters from a plain list on every message, so adding a filter while messages pass races with
 * the threads reading it. This protocol installs one filter per direction when it is created, and those filters read
 * the rules from concurrent lists. A rule added or cleared applies to the messages that pass after the call.
 * </p>
 *
 * <p>
 * A node has at most one instance, right above the transport, so every other protocol of the stack sees a dropped
 * message as lost on the network.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
final class TransportDrop extends DROP {

    private final List<Predicate<Message>> upRules = new CopyOnWriteArrayList<>();
    private final List<Predicate<Message>> downRules = new CopyOnWriteArrayList<>();
    private final LongAdder dropped = new LongAdder();

    private TransportDrop() {
        addUpFilter(message -> matches(upRules, message));
        addDownFilter(message -> matches(downRules, message));
    }

    /**
     * Returns the node's instance, inserting it right above the transport the first time.
     * <p>
     * Concurrent calls insert one instance only.
     * </p>
     *
     * @param stack the node's protocol stack.
     * @return the instance in the stack.
     */
    public static TransportDrop insert(ProtocolStack stack) {
        Optional<TransportDrop> existing = find(stack);
        if (existing.isPresent())
            return existing.get();

        TransportDrop drop = new TransportDrop();
        // A protocol is inserted to a specific stack instance.
        // We synchronise over the stack to ensure we only register the protocol once.
        synchronized (stack) {
            existing = find(stack);
            if (existing.isPresent())
                return existing.get();
            stack.insertProtocolInStack(drop, stack.getTransport(), ProtocolStack.Position.ABOVE);
        }
        return drop;
    }

    /**
     * Returns the node's instance, if a rule was ever added.
     *
     * @param stack the node's protocol stack.
     * @return the instance, or empty if none was inserted.
     */
    public static Optional<TransportDrop> find(ProtocolStack stack) {
        return Optional.ofNullable(stack.findProtocol(TransportDrop.class));
    }

    /**
     * Starts dropping the messages a rule matches in one direction.
     *
     * @param down {@code true} for messages on their way down to the network, {@code false} on their way up.
     * @param rule the rule; it is called concurrently by every thread passing messages.
     */
    public void add(boolean down, Predicate<Message> rule) {
        if (down) downRules.add(rule);
        else upRules.add(rule);
    }

    /**
     * Removes every rule, so every message passes again.
     */
    public void clear() {
        upRules.clear();
        downRules.clear();
    }

    /**
     * Returns how many messages this protocol dropped.
     *
     * @return the number of messages dropped since the protocol was inserted.
     */
    public long dropped() {
        return dropped.sum();
    }

    private boolean matches(List<Predicate<Message>> rules, Message message) {
        for (Predicate<Message> rule : rules) {
            if (rule.test(message)) {
                dropped.increment();
                return true;
            }
        }
        return false;
    }
}
