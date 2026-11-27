package org.jgroups.compatibility.operations;

import org.jgroups.compatibility.JGroupsNodeContext;
import org.jgroups.compatibility.JGroupsOperation;
import org.jgroups.conf.ClassConfigurator;
import org.jgroups.stack.Protocol;
import org.jgroups.stack.ProtocolStack;

import java.util.stream.Stream;

/**
 * Operations that drop messages by header type on a node.
 *
 * <p>
 * Dropping a type of one protocol's header makes that protocol lose those messages while the rest of the stack works
 * normally, for example a coordinator whose join response never reaches the joiner. Rules add up until
 * {@link #clear()} removes them all.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
public final class Drop {

    private Drop() { }

    /**
     * Returns an operation that drops the messages a protocol sends with the given header type.
     *
     * @param protocol the protocol that owns the header, for example {@code GMS.class}.
     * @param type     the name of the header type's constant, for example {@code "JOIN_RSP"}.
     * @return the operation; it fails if the node's stack does not contain the protocol.
     */
    public static JGroupsOperation<Void> down(Class<? extends Protocol> protocol, String type) {
        return new AddRule(protocol, type, true);
    }

    /**
     * Returns an operation that drops the messages with the given header type before the protocol receives them.
     *
     * @param protocol the protocol that owns the header.
     * @param type     the name of the header type's constant.
     * @return the operation; it fails if the node's stack does not contain the protocol.
     */
    public static JGroupsOperation<Void> up(Class<? extends Protocol> protocol, String type) {
        return new AddRule(protocol, type, false);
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

    private static Stream<DROP_BY_HEADER> instances(ProtocolStack stack) {
        return stack.getProtocols().stream()
                .filter(DROP_BY_HEADER.class::isInstance)
                .map(DROP_BY_HEADER.class::cast);
    }

    /**
     * Adds a rule, inserting the drop protocol below the owning protocol the first time.
     *
     * @param protocol the protocol that owns the header.
     * @param type     the name of the header type's constant.
     * @param down     {@code true} for messages on their way down.
     */
    private record AddRule(Class<? extends Protocol> protocol, String type, boolean down) implements JGroupsOperation<Void> {

        @Override
        public Void apply(JGroupsNodeContext ctx) throws Exception {
            ProtocolStack stack = ctx.channel().getProtocolStack();
            short id = ClassConfigurator.getProtocolId(protocol);
            DROP_BY_HEADER drop = instances(stack)
                    .filter(d -> d.owner() == id)
                    .findFirst()
                    .orElse(null);
            if (drop == null) {
                drop = new DROP_BY_HEADER(id);
                // Throws if the protocol is not in the stack.
                stack.insertProtocol(drop, ProtocolStack.Position.BELOW, protocol);
            }
            drop.add(down, type);
            return null;
        }
    }

    /**
     * Removes every rule; the drop protocols stay in the stack and let every message pass.
     */
    private record Clear() implements JGroupsOperation<Void> {

        @Override
        public Void apply(JGroupsNodeContext ctx) {
            instances(ctx.channel().getProtocolStack()).forEach(DROP_BY_HEADER::clear);
            return null;
        }
    }

    /**
     * Sums the messages dropped by every drop protocol of the node.
     */
    private record Dropped() implements JGroupsOperation<Long> {

        @Override
        public Long apply(JGroupsNodeContext ctx) {
            return instances(ctx.channel().getProtocolStack())
                    .mapToLong(DROP_BY_HEADER::dropped)
                    .sum();
        }
    }
}
