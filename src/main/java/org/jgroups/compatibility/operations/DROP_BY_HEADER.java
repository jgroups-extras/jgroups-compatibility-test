package org.jgroups.compatibility.operations;

import org.jgroups.Header;
import org.jgroups.Message;
import org.jgroups.stack.Protocol;
import org.jgroups.util.MessageBatch;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.LongAdder;

/**
 * Drops the messages that carry a given type of one protocol's header.
 *
 * <p>
 * An instance sits directly below the protocol that owns the header. Dropped messages never reach that protocol,
 * while the protocols below it, such as UNICAST3 and NAKACK2, treat them as delivered and never retransmit them. This
 * matches a message the owner sent or received and then lost, without breaking the reliable layers.
 * </p>
 *
 * <p>
 * Header types are given by the name of their constant, for example {@code JOIN_RSP}, and resolved against the
 * node's own version of the header class. Without rules, every message passes unchanged.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
final class DROP_BY_HEADER extends Protocol {

    private final short owner;
    private final List<Rule> rules = new CopyOnWriteArrayList<>();
    private final LongAdder dropped = new LongAdder();

    /**
     * Creates a protocol that drops messages by the header of the given protocol.
     *
     * @param owner the id of the protocol that owns the header, as {@code ClassConfigurator} assigns it.
     */
    DROP_BY_HEADER(short owner) {
        this.owner = owner;
    }

    /**
     * Returns the id of the protocol whose header this protocol inspects.
     *
     * @return the protocol id.
     */
    short owner() {
        return owner;
    }

    /**
     * Starts dropping the messages with the given header type in one direction.
     *
     * @param down {@code true} to drop messages on their way down to the network, {@code false} on their way up.
     * @param type the name of the header type's constant.
     */
    void add(boolean down, String type) {
        rules.add(new Rule(down, type));
    }

    /**
     * Stops dropping messages.
     */
    void clear() {
        rules.clear();
    }

    /**
     * Returns how many messages this protocol dropped.
     *
     * @return the number of dropped messages since the protocol was inserted.
     */
    long dropped() {
        return dropped.sum();
    }

    @Override
    public Object down(Message msg) {
        return drops(msg, true) ? null : down_prot.down(msg);
    }

    @Override
    public Object up(Message msg) {
        return drops(msg, false) ? null : up_prot.up(msg);
    }

    @Override
    public void up(MessageBatch batch) {
        for (Iterator<Message> it = batch.iterator(); it.hasNext();) {
            if (drops(it.next(), false))
                it.remove();
        }

        if (!batch.isEmpty())
            up_prot.up(batch);
    }

    /**
     * Returns whether a message matches a rule, counting it as dropped if it does.
     *
     * @param message the message passing this protocol.
     * @param down    {@code true} if the message is on its way down.
     * @return {@code true} if the message must be dropped.
     */
    private boolean drops(Message message, boolean down) {
        if (rules.isEmpty())
            return false;

        Header header = message.getHeader(owner);
        if (header == null)
            return false;

        for (Rule rule : rules) {
            if (rule.down() == down && rule.matches(header)) {
                dropped.increment();
                return true;
            }
        }
        return false;
    }

    /**
     * Drops messages with one header type in one direction.
     *
     * @param down {@code true} for messages on their way down.
     * @param type the name of the header type's constant.
     */
    private record Rule(boolean down, String type) {

        // Constant values by header class, resolved once.
        // Empty if the class has no such constant.
        private static final Map<Class<?>, Map<String, Optional<Object>>> CONSTANTS = new ConcurrentHashMap<>();

        /**
         * Returns whether a header has this rule's type.
         *
         * @param header a header of the owning protocol.
         * @return {@code true} if the header's type equals the value of the constant named by this rule.
         */
        public boolean matches(Header header) {
            Optional<Object> expected = CONSTANTS.computeIfAbsent(header.getClass(), k -> new ConcurrentHashMap<>())
                    .computeIfAbsent(type, k -> constant(header.getClass(), k));
            return expected.isPresent() && Objects.equals(expected.get(), typeOf(header));
        }

        /**
         * Returns the value of a static constant declared by a header class or a class enclosing it.
         * <p>
         * Constants such as {@code GmsHeader.JOIN_RSP} are declared by the header class itself, others by the protocol
         * that encloses the header class.
         * </p>
         *
         * @param clazz the class of a header.
         * @param name  the name of the constant.
         * @return the constant's value, or empty if neither class declares it.
         */
        private static Optional<Object> constant(Class<?> clazz, String name) {
            for (Class<?> c = clazz; c != null; c = c.getEnclosingClass()) {
                try {
                    Field field = c.getDeclaredField(name);
                    if (Modifier.isStatic(field.getModifiers())) {
                        field.setAccessible(true);
                        return Optional.ofNullable(field.get(null));
                    }
                } catch (NoSuchFieldException | IllegalAccessException ignore) {
                    // Not declared here, try the enclosing class
                }
            }
            return Optional.empty();
        }

        /**
         * Returns the type a header carries.
         *
         * @param header a header.
         * @return the value of the header's {@code type} field, or {@code null} if it has none.
         */
        private static Object typeOf(Header header) {
            for (Class<?> c = header.getClass(); c != null; c = c.getSuperclass()) {
                try {
                    Field field = c.getDeclaredField("type");
                    field.setAccessible(true);
                    return field.get(header);
                } catch (NoSuchFieldException | IllegalAccessException ignore) {
                    // Declared by a superclass, if at all
                }
            }
            return null;
        }
    }
}
