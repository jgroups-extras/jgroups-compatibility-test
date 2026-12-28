package org.jgroups.compatibility.operations;

import org.jgroups.Message;
import org.jgroups.blocks.ResponseMode;
import org.jgroups.compatibility.JGroupsNodeDriver;

import java.io.Serializable;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;

/**
 * A call to a method of the server object of {@code RpcDispatcher}.
 *
 * <p>
 * A request names the method and lists its parameters in order, each with the type the method declares. The node
 * looks up the method by those types, so a {@code long} parameter is given as {@code long.class}, even though its value
 * is boxed. Values must be JDK types, which every JGroups version marshals the same way.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
public final class RpcRequest implements Serializable {

    private final String method;
    private final List<Class<?>> types;
    private final List<Object> values;

    // Null targets means every member.
    private final List<Integer> targets;
    // Empty means no member is excluded.
    private final List<Integer> excluded;
    private final ResponseMode mode;
    private final EnumSet<Message.Flag> flags;

    /**
     * Creates a request.
     *
     * @param method   the name of the method.
     * @param types    the declared type of each parameter.
     * @param values   the value of each parameter.
     * @param targets  the indices of the nodes to call, {@code null} for every member.
     * @param excluded the indices of the nodes that must not run the call.
     * @param mode     the responses the caller waits for.
     * @param flags    the flags the request carries.
     */
    private RpcRequest(String method, List<Class<?>> types, List<Object> values, List<Integer> targets, List<Integer> excluded, ResponseMode mode, EnumSet<Message.Flag> flags) {
        this.method = method;
        this.types = List.copyOf(types);
        // Values might contain `null` entries.
        this.values = new ArrayList<>(values);
        this.targets = targets == null ? null : List.copyOf(targets);
        this.excluded = List.copyOf(excluded);
        this.mode = mode;
        this.flags = flags;
    }

    /**
     * Returns a request for a method without parameters.
     *
     * @param name the name of the method on the server object.
     * @return the request.
     * @throws NullPointerException if {@code name} is null.
     */
    public static RpcRequest method(String name) {
        return new RpcRequest(Objects.requireNonNull(name, "name"), List.of(), List.of(), null, List.of(), ResponseMode.GET_ALL, EnumSet.noneOf(Message.Flag.class));
    }

    /**
     * Returns a request with one more parameter, after those given before.
     * <p>
     * The node finds the method by the declared types, so {@code type} is the type in the method's signature, such as
     * {@code long.class} for a {@code long}, and the value is its boxed form. The value must be a JDK type, which
     * every JGroups version marshals the same way.
     * </p>
     *
     * @param type  the type the method declares for the parameter.
     * @param value the value of the parameter, {@code null} only for a type that is not primitive.
     * @return a new request with the parameter added.
     * @throws NullPointerException     if {@code type} is null.
     * @throws IllegalArgumentException if {@code value} does not fit {@code type}, or is null for a primitive type.
     */
    public RpcRequest parameter(Class<?> type, Object value) {
        Objects.requireNonNull(type, "type");
        // The wrapper of a primitive type, or the type itself.
        Class<?> boxed = MethodType.methodType(type).wrap().returnType();
        if (value == null ? type.isPrimitive() : !boxed.isInstance(value))
            throw new IllegalArgumentException(String.format("Parameter %d of %s is a %s, which does not fit %s",
                    types.size(), method, value == null ? "null" : value.getClass().getName(), type.getName()));

        List<Class<?>> newTypes = new ArrayList<>(types);
        newTypes.add(type);
        List<Object> newValues = new ArrayList<>(values);
        newValues.add(value);
        return new RpcRequest(method, newTypes, newValues, targets, excluded, ResponseMode.GET_ALL, flags);
    }

    /**
     * Returns a request that calls only the given nodes, instead of every member.
     * <p>
     * The caller sends the request to each target on its own, so the other members never receive it. The caller runs
     * the call only if it is one of the targets.
     * </p>
     *
     * @param nodes the nodes to call.
     * @return a new request with those targets, replacing any given before.
     * @throws IllegalArgumentException if {@code nodes} is empty.
     */
    public RpcRequest targets(Collection<JGroupsNodeDriver> nodes) {
        if (nodes.isEmpty())
            throw new IllegalArgumentException("A call to " + method + " needs at least one target");
        // Addresses cannot be serialized, so the nodes travel as indices.
        List<Integer> targets = nodes.stream().map(JGroupsNodeDriver::index).toList();
        return new RpcRequest(method, types, values, targets, excluded, ResponseMode.GET_ALL, flags);
    }

    /**
     * Returns a request that the given nodes must not run, even when they are among its destinations.
     * <p>
     * The request carries the list of excluded nodes, and each of them drops the request on receipt. The caller does
     * not wait for their responses, so they are absent from the result.
     * </p>
     *
     * @param nodes the nodes to exclude.
     * @return a new request with those nodes excluded, replacing any given before.
     * @throws IllegalArgumentException if {@code nodes} is empty.
     */
    public RpcRequest excluded(Collection<JGroupsNodeDriver> nodes) {
        if (nodes.isEmpty())
            throw new IllegalArgumentException("A call to " + method + " needs at least one node to exclude");
        List<Integer> excluded = nodes.stream().map(JGroupsNodeDriver::index).toList();
        return new RpcRequest(method, types, values, targets, excluded, ResponseMode.GET_ALL, flags);
    }

    /**
     * Returns a request whose caller waits for the given responses, instead of all of them.
     * <p>
     * With {@link ResponseMode#GET_NONE}, the members do not reply, and the caller returns without waiting for them
     * to run the call.
     * </p>
     *
     * @param mode the responses to wait for.
     * @return a new request with that mode, replacing any given before.
     * @throws NullPointerException if {@code mode} is null.
     */
    public RpcRequest mode(ResponseMode mode) {
        return new RpcRequest(method, types, values, targets, excluded, Objects.requireNonNull(mode, "mode"), flags);
    }

    /**
     * Returns a request that carries the given message flags.
     * <p>
     * Every member's reply carries the same flags, so they change how both the request and the replies are
     * delivered.
     * </p>
     *
     * @param flags the flags to set.
     * @return a new request with those flags, replacing any given before.
     * @throws NullPointerException if {@code flags} or one of them is null.
     */
    public RpcRequest flags(Message.Flag... flags) {
        return new RpcRequest(method, types, values, targets, excluded, mode, EnumSet.copyOf(List.of(flags)));
    }

    /**
     * Returns the name of the method.
     *
     * @return the method name.
     */
    String method() {
        return method;
    }

    /**
     * Returns the declared types of the parameters.
     *
     * @return a new array with one type per parameter, in order.
     */
    Class<?>[] types() {
        return types.toArray(new Class<?>[0]);
    }

    /**
     * Returns the values of the parameters.
     *
     * @return a new array with one value per parameter, in order.
     */
    Object[] values() {
        return values.toArray();
    }

    /**
     * Returns the nodes to call.
     *
     * @return the indices of the targets, or {@code null} for every member.
     */
    List<Integer> targets() {
        return targets;
    }

    /**
     * Returns the nodes that must not run the call.
     *
     * @return the indices of the excluded nodes, empty when none is excluded.
     */
    List<Integer> excluded() {
        return excluded;
    }

    /**
     * Returns the responses the caller waits for.
     *
     * @return the response mode, {@link ResponseMode#GET_ALL} unless given.
     */
    ResponseMode mode() {
        return mode;
    }

    /**
     * Returns the flags the request carries.
     *
     * @return a new array with every flag, empty when none is set.
     */
    Message.Flag[] flags() {
        return flags.toArray(new Message.Flag[0]);
    }

    @Override
    public String toString() {
        return method + types + " " + mode
                + (flags.isEmpty() ? "" : " " + flags)
                + (targets == null ? "" : " to " + targets)
                + (excluded.isEmpty() ? "" : " excluding " + excluded);
    }
}
