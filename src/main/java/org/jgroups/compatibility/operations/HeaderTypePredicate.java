package org.jgroups.compatibility.operations;

import org.jgroups.Header;
import org.jgroups.Message;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * Matches the messages that carry one type of one protocol's header.
 *
 * <p>
 * A header type is given by the name of its constant, for example {@code JOIN_RSP}, and resolved against the node's
 * own version of the header class, so the same rule works whatever value a version gives the constant.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
final class HeaderTypePredicate implements Predicate<Message> {

    // JGroups has no common accessor for a header's type.
    // Each header class declares its own type field and constants, and only some expose a getter, so both are read by reflection.
    // Constant values by header class, resolved once.
    // Empty if the class has no such constant.
    private static final Map<Class<?>, Map<String, Optional<Object>>> CONSTANTS = new ConcurrentHashMap<>();

    private final short protocol;
    private final String type;

    /**
     * Creates a rule for one header type.
     *
     * @param protocol the id of the protocol that owns the header, as {@code ClassConfigurator} assigns it.
     * @param type     the name of the header type's constant.
     */
    HeaderTypePredicate(short protocol, String type) {
        this.protocol = protocol;
        this.type = type;
    }

    @Override
    public boolean test(Message message) {
        Header header = message.getHeader(protocol);
        if (header == null)
            return false;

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
        // Walks outwards through enclosing classes, never to superclasses, because header types are not inherited.
        for (Class<?> c = clazz; c != null; c = c.getEnclosingClass()) {
            try {
                Field field = c.getDeclaredField(name);
                if (Modifier.isStatic(field.getModifiers())) {
                    // JGroups runs on the node's classpath, in the unnamed module, so private fields can be opened.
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
        // Walks up through superclasses, because some headers inherit the field from a common base class.
        for (Class<?> c = header.getClass(); c != null; c = c.getSuperclass()) {
            try {
                // We assume all the protocols will have a `type` field with the protocol id.
                // Might be true, might not be true forever.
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
