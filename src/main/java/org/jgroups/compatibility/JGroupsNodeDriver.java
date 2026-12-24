package org.jgroups.compatibility;

/**
 * Controls one JGroups node running in its own JVM.
 *
 * <p>
 * Every node runs a single version of JGroups for its whole life. Starting a node again after {@link #stop()} or
 * {@link #kill()} creates a new JVM with the same index and version, which joins the cluster as a new member with a
 * new logical name.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
public sealed interface JGroupsNodeDriver permits ForkedNode {

    /**
     * Returns the index of this node in its cluster.
     *
     * @return the index, starting at 0.
     */
    int index();

    /**
     * Returns the logical name JGroups generated for this node.
     * <p>
     * The name changes every time the node starts. A node that is still starting has its name once it begins to
     * join the cluster.
     * </p>
     *
     * @return the logical name; {@code null} if the node has not begun to join yet.
     * @throws IllegalStateException if the node is not running.
     */
    String name();

    /**
     * Returns the JGroups version this node runs.
     *
     * @return the version.
     */
    JGroupsVersion version();

    /**
     * Returns whether this node's JVM is running.
     *
     * @return {@code true} between a successful {@link #start()} and the next {@link #stop()} or {@link #kill()}.
     */
    boolean isRunning();

    /**
     * Starts this node and returns once it has joined the cluster.
     * <p>
     * On return, the node's view contains the node itself and the members it joined.
     * </p>
     *
     * @throws IllegalStateException if the node is already running, or its JVM fails to start or join in time.
     */
    void start();

    /**
     * Stops this node gracefully.
     * <p>
     * The node leaves the cluster, so the remaining members install a view without it. A node that does not exit in
     * time is killed. Does nothing if the node is not running.
     * </p>
     */
    void stop();

    /**
     * Kills this node's JVM without leaving the cluster.
     * <p>
     * The remaining members only notice through failure detection. Does nothing if the node is not running.
     * </p>
     */
    void kill();

    /**
     * Pauses this node's JVM without closing its connections, as a long garbage collection pause would.
     * <p>
     * The node stops sending and processing messages, but the operating system keeps its sockets open, so the other
     * members only notice through heartbeats. Every call that reaches the paused node, such as {@link #view()} or
     * {@link #query(JGroupsQuery)}, blocks until it is resumed. {@link #resume()}, {@link #stop()} and {@link #kill()}
     * still work. Pausing a paused node does nothing.
     * </p>
     * <p>
     * Pausing relies on Unix signals.
     * </p>
     *
     * @throws IllegalStateException if the node is not running, or the system fails to pause it.
     */
    void pause();

    /**
     * Resumes this node's JVM after {@link #pause()}.
     * <p>
     * The node continues where it stopped, with the view it held then, so it must merge back if the other members
     * removed it meanwhile. Resuming a node that is not paused does nothing.
     * </p>
     *
     * @throws IllegalStateException if the node is not running, or the system fails to resume it.
     */
    void resume();

    /**
     * Returns the view currently installed on this node.
     * <p>
     * Comparing the views of several nodes shows whether they agree on the membership.
     * </p>
     *
     * @return the current view.
     * @throws IllegalStateException if the node is not running.
     */
    JGroupsView view();

    /**
     * Sends one message to every member of the cluster, including this node.
     *
     * @param payloadSize the size of the payload in bytes; payloads above the stack's fragmentation size are
     *                    fragmented.
     * @throws IllegalStateException if the node is not running.
     */
    void multicast(int payloadSize);

    /**
     * Sends one message to a single node.
     *
     * @param index       the index of the receiving node.
     * @param payloadSize the size of the payload in bytes.
     * @throws IllegalStateException if this node or the receiving node is not running.
     */
    void send(int index, int payloadSize);

    /**
     * Returns how many messages from the given node this node received intact and in the order they were sent.
     * <p>
     * The node's multicasts and its unicasts to this node are ordered separately, and each stops counting at its first
     * message that is corrupt, duplicated or out of order. A test that expects an exact count therefore sees any of
     * those as a count that never reaches it, and the node's log names the message. The count covers the life of this
     * node's JVM: it keeps growing across test methods and starts again from 0 when the node is started again. A
     * sending node that is started again is a new member, so its messages are counted from 0 as well.
     * </p>
     *
     * @param index the index of the sending node.
     * @return the number of messages received intact and in order from that node.
     * @throws IllegalStateException if this node is not running.
     */
    long received(int index);

    /**
     * Runs an operation inside this node's JVM and returns its result.
     * <p>
     * The operation runs against the node's own version of JGroups, so a test can change what the node's protocol
     * stack does or read state no other method exposes. Nodes are referred to by index inside operations as well.
     * </p>
     *
     * @param operation the operation to run.
     * @param <T>       the type of the result.
     * @return the operation's result.
     * @throws IllegalStateException if this node is not running or the operation fails; the cause is the operation's
     *                               failure.
     */
    <T> T execute(JGroupsOperation<T> operation);

    /**
     * Reads state of this node over its JMX connection and returns it.
     * <p>
     * The query runs in the test JVM against what the node exposes in JMX, such as the counters of its protocols, so
     * reading never changes the node. State that JMX does not expose is read with {@link #execute(JGroupsOperation)}.
     * </p>
     *
     * @param query the query to run.
     * @param <T>   the type of the result.
     * @return the query's result.
     * @throws IllegalStateException if this node is not running or the query fails; the cause is the query's failure.
     */
    <T> T query(JGroupsQuery<T> query);
}
