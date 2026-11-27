package org.jgroups.compatibility;

import java.io.Serializable;

/**
 * An action that runs inside a node's JVM, against that node's version of JGroups.
 *
 * <p>
 * The harness serializes the operation, sends it to the node and returns its result to the caller. Since it runs on
 * the node, an operation can use the node's channel and protocol stack directly, to change what the stack does or to
 * read state that {@link JGroupsNodeDriver} does not expose.
 * </p>
 *
 * <p>
 * Implementations must follow these rules:
 * </p>
 * <ul>
 *     <li>Be a named class, record or nested class in a package under {@code org.jgroups}, never a lambda. The node
 *     only deserializes classes from {@code org.jgroups}, and a lambda would make it load the test class that declares
 *     it.</li>
 *     <li>Use only JGroups API that exists in 5.5.0. Newer API fails with {@link NoSuchMethodError} on older
 *     nodes.</li>
 *     <li>Return {@code null}, a JDK type or a serializable harness type. JGroups types are not serializable, and the
 *     test JVM has a different version of them.</li>
 * </ul>
 *
 * @param <T> the type of the result.
 * @author José Bolina
 * @since 1.0
 */
public interface JGroupsOperation<T> extends Serializable {

    /**
     * Runs the operation on the node.
     *
     * @param ctx the node the operation runs on.
     * @return the result, sent back to the test JVM.
     * @throws Exception if the operation fails; the caller of {@link JGroupsNodeDriver#execute(JGroupsOperation)}
     * receives it as the cause of the failure.
     */
    T apply(JGroupsNodeContext ctx) throws Exception;
}
