package org.jgroups.compatibility;

import org.jgroups.Address;
import org.jgroups.BytesMessage;
import org.jgroups.JChannel;
import org.jgroups.Message;
import org.jgroups.Receiver;
import org.jgroups.Version;
import org.jgroups.View;
import org.jgroups.jmx.JmxConfigurator;
import org.jgroups.util.NameCache;

import java.lang.management.ManagementFactory;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;

import javax.management.ObjectName;
import javax.management.StandardMBean;

/**
 * Runs one JGroups node inside a forked JVM and executes the commands the harness sends over JMX.
 *
 * <p>
 * The forked JVM has only one version of JGroups on its classpath, which may be any release from 5.5.0 on. The agent
 * is compiled against the current build, so it must only use JGroups API that already exists in 5.5.0. Using newer
 * API shows up as a {@link NoSuchMethodError} the first time the agent runs on an older release.
 * </p>
 *
 * <p>
 * The agent never outlives the JVM that forked it, so a test run that crashes leaves no node running.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
final class NodeAgent {

    static final String OBJECT_NAME = "org.jgroups.compatibility:type=NodeAgent";

    /**
     * Starts the agent and blocks until the harness closes it.
     *
     * @param args the stack file, as a classpath resource.
     * @throws Exception if the channel cannot be created or the MBean cannot be registered.
     */
    static void main(String[] args) throws Exception {
        // Exits as soon as the JVM that forked this one is gone, also if it was killed.
        ProcessHandle.current().parent().ifPresent(parent ->
                parent.onExit().thenRun(() -> Runtime.getRuntime().halt(1)));

        System.out.println("Starting JGroups remote agent at version: " + Version.printVersion());

        Node node = new Node(args[0]);
        ManagementFactory.getPlatformMBeanServer()
                .registerMBean(new StandardMBean(node, Control.class), new ObjectName(OBJECT_NAME));
        node.closed.await();
        System.exit(0);
    }

    /**
     * The commands the harness sends to a node over JMX.
     * <p>
     * Only JDK types cross the connection, so the harness never needs the node's version of JGroups. Members are
     * identified by logical name; the harness maps names to indices.
     * </p>
     */
    public interface Control {

        /**
         * Returns the logical name JGroups generated for this node.
         *
         * @return the node's logical name, a new one on every start of the node; {@code null} until the node starts to
         * connect.
         */
        String name();

        /**
         * Registers the node's channel and protocols in JMX under the cluster name, then connects the channel to the
         * cluster and returns once it has joined.
         *
         * @param cluster the cluster name.
         * @throws Exception if the channel cannot be registered or cannot connect.
         */
        void connect(String cluster) throws Exception;

        /**
         * Returns the view currently installed on the node.
         *
         * @return the view id followed by the logical names of the members in view order; empty if the node has no
         * view yet.
         */
        String[] view();

        /**
         * Sends one message to every member of the cluster.
         * <p>
         * Multicasts are numbered in the order this node sends them, also when several threads send at once.
         * </p>
         *
         * @param payloadSize the size of the payload in bytes, at least 8.
         * @throws Exception if the message cannot be sent.
         */
        void multicast(int payloadSize) throws Exception;

        /**
         * Sends one message to a single member.
         * <p>
         * Unicasts to a member are numbered in the order this node sends them, also when several threads send at once.
         * </p>
         *
         * @param member      the logical name of the receiving member.
         * @param payloadSize the size of the payload in bytes, at least 8.
         * @throws Exception if the member is not in the current view or the message cannot be sent.
         */
        void send(String member, int payloadSize) throws Exception;

        /**
         * Returns how many messages from a member this node received intact and in the order they were sent.
         * <p>
         * A member's multicasts and its unicasts to this node are two streams, each in its own order. Each stream stops
         * counting at its first message that is corrupt, duplicated or out of order, and the node's log names that
         * message.
         * </p>
         *
         * @param member the logical name of the sending member.
         * @return the number of messages counted on both streams from that member.
         */
        long received(String member);

        /**
         * Runs an operation on this node and returns its result.
         * <p>
         * The call returns once the operation completed. Several operations can run at the same time, for example one
         * while another call still waits in {@link #connect(String)}.
         * </p>
         *
         * @param <T>       the type of the operation's result.
         * @param operation the operation to run.
         * @param members   the logical name of every node of the cluster, by index; {@code null} for a node without a
         *                  name yet.
         * @return the operation's result.
         * @throws Exception if the operation fails.
         */
        <T> T execute(JGroupsOperation<T> operation, String[] members) throws Exception;

        /**
         * Closes the channel and lets the agent's JVM exit.
         */
        void close();
    }

    /**
     * Executes the harness's commands on the node's channel.
     *
     * <p>
     * Counts every message the channel receives intact, per sender, so the harness can check that traffic between
     * versions arrives unchanged.
     * </p>
     */
    private static final class Node implements Control {
        private final JChannel channel;
        private final SentStream multicasts = new SentStream();
        private final Map<String, SentStream> unicasts = new ConcurrentHashMap<>();
        private final Map<StreamKey, ReceivedStream> received = new ConcurrentHashMap<>();
        private final CountDownLatch closed = new CountDownLatch(1);

        /**
         * Creates the node's channel without connecting it.
         *
         * @param stack the stack file, as a classpath resource.
         * @throws Exception if the stack cannot be created.
         */
        private Node(String stack) throws Exception {
            JChannel ch = new JChannel(stack);
            ch.setReceiver(new Receiver() {
                @Override
                public void receive(Message msg) {
                    // A multicast has no destination.
                    // Multicasts and unicasts are ordered separately.
                    StreamKey key = new StreamKey(String.valueOf(msg.getSrc()), msg.getDest() == null);
                    received.computeIfAbsent(key, ReceivedStream::new).accept(msg);
                }
            });
            this.channel = ch;
        }

        @Override
        public String name() {
            return channel.getName();
        }

        @Override
        public void connect(String cluster) throws Exception {
            // Registered before connecting, so queries can read the protocols from the node's first view on.
            JmxConfigurator.registerChannel(channel, ManagementFactory.getPlatformMBeanServer(), JGroupsQuery.JMX_DOMAIN, cluster, true);
            channel.connect(cluster);
        }

        @Override
        public String[] view() {
            View view = channel.getView();
            if (view == null)
                return new String[0];

            // One call returns id and members together.
            String[] result = new String[view.size() + 1];
            result[0] = String.valueOf(view.getViewId().getId());
            int i = 1;
            for (Address member : view.getMembers()) {
                result[i++] = String.valueOf(member);
            }
            return result;
        }

        @Override
        public void multicast(int payloadSize) throws Exception {
            multicasts.send(channel, null, payloadSize);
        }

        @Override
        public void send(String member, int payloadSize) throws Exception {
            unicasts.computeIfAbsent(member, k -> new SentStream())
                    .send(channel, address(member), payloadSize);
        }

        @Override
        public long received(String member) {
            return received.values().stream()
                    .filter(stream -> Objects.equals(member, stream.key().sender()))
                    .mapToLong(ReceivedStream::received)
                    .sum();
        }

        @Override
        public <T> T execute(JGroupsOperation<T> operation, String[] members) throws Exception {
            return operation.apply(new Context(channel, members));
        }

        @Override
        public void close() {
            try {
                channel.close();
            } finally {
                closed.countDown();
            }
        }

        /**
         * Returns the address of the member with the given logical name in the current view.
         *
         * @param member the logical name of the member.
         * @return the member's address.
         * @throws IllegalArgumentException if no member of the current view has that name.
         */
        private Address address(String member) {
            View view = channel.getView();
            if (view != null) {
                for (Address address : view.getMembers()) {
                    if (Objects.equals(member, String.valueOf(address)))
                        return address;
                }
            }

            throw new IllegalArgumentException(member + " is not a member of " + view);
        }

        /**
         * Identifies one stream of messages a node receives.
         *
         * @param sender    the logical name of the sending member.
         * @param multicast {@code true} for the sender's multicasts, {@code false} for its unicasts to this node.
         */
        private record StreamKey(String sender, boolean multicast) { }

        /**
         * Numbers the messages a node sends on one stream.
         * <p>
         * Safe to call from several threads at once. Messages leave in the order of their numbers.
         * </p>
         */
        private static final class SentStream {
            // Guarded by this.
            // Identifies the number of the next message.
            private long next;

            /**
             * Sends the next message of this stream.
             * <p>
             * The number is taken and the message sent under one lock, so a concurrent send cannot overtake it. This also
             * ensures that a send and increment are performed atomically. This ensures that JGroups sees the messages in
             * the same order we submit them.
             * </p>
             *
             * @param channel     the node's channel.
             * @param destination the receiving member, or {@code null} for a multicast.
             * @param payloadSize the size of the payload in bytes.
             * @throws Exception if the message cannot be sent; its number is then used by the next message.
             */
            public synchronized void send(JChannel channel, Address destination, int payloadSize) throws Exception {
                channel.send(new BytesMessage(destination, HarnessPayload.create(next, payloadSize)));
                next++;
            }
        }

        /**
         * Counts the messages a node receives on one stream, until the first one that is corrupt, duplicated or out of order.
         * <p>
         * Safe to call from several threads at once.
         * </p>
         */
        private static final class ReceivedStream {
            private final StreamKey key;

            // Guarded by this.
            // The number of the next message expected, which is also how many were counted.
            private long next;
            private boolean stopped;

            /**
             * Creates a stream with nothing received.
             *
             * @param key the stream.
             */
            private ReceivedStream(StreamKey key) {
                this.key = key;
            }

            /**
             * Returns the stream this counts.
             *
             * @return the stream.
             */
            public StreamKey key() {
                return key;
            }

            /**
             * Counts a received message if it is intact and the next one of the stream, and stops counting otherwise.
             *
             * @param message a message delivered by the channel.
             */
            public synchronized void accept(Message message) {
                if (stopped)
                    return;

                boolean intact = HarnessPayload.isIntact(message);
                if (intact && HarnessPayload.sequence(message) == next) {
                    next++;
                    return;
                }

                stopped = true;
                System.out.printf("Stopped counting %s: expected message %d, received %s%n",
                        key, next, intact ? "message " + HarnessPayload.sequence(message) : "a corrupt message");
            }

            /**
             * Returns how many messages were counted.
             *
             * @return the number of messages received intact and in order before the first that was not.
             */
            public synchronized long received() {
                return next;
            }
        }
    }

    record Context(JChannel channel, String[] members) implements JGroupsNodeContext {
        @Override
        public Address address(int index) {
            String name = index >= 0 && index < members().length
                    ? members[index]
                    : null;
            if (name == null)
                throw new IllegalArgumentException("node " + index + " has no name yet");

            View view = channel.getView();
            if (view != null) {
                for (Address address : view.getMembers()) {
                    if (Objects.equals(name, String.valueOf(address)))
                        return address;
                }
            }

            // A joiner is not in the view yet, but discovery already cached its name.
            for (Map.Entry<Address, String> entry : NameCache.getContents().entrySet()) {
                if (Objects.equals(name, entry.getValue()))
                    return entry.getKey();
            }

            throw new IllegalArgumentException(String.format("Node %d (%s) is unknown to %s", index, name, channel.getName()));
        }

        @Override
        public int index(Address address) {
            // Same rendering as view(), which prints logical names
            String name = String.valueOf(address);
            for (int i = 0; i < members.length; i++) {
                if (Objects.equals(name, members[i]))
                    return i;
            }
            throw new IllegalArgumentException(name + " is not a node of the cluster");
        }
    }
}
