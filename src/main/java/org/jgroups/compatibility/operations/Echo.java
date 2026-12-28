package org.jgroups.compatibility.operations;

import org.jgroups.Address;
import org.jgroups.BytesMessage;
import org.jgroups.Event;
import org.jgroups.JChannel;
import org.jgroups.Message;
import org.jgroups.UpHandler;
import org.jgroups.blocks.RequestCorrelator;
import org.jgroups.compatibility.JGroupsNodeContext;
import org.jgroups.compatibility.JGroupsNodeDriver;
import org.jgroups.compatibility.JGroupsOperation;
import org.jgroups.conf.ClassConfigurator;
import org.jgroups.util.Util;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Operations that send requests as plain messages with a {@code RequestCorrelator} header, and answer them with the
 * request's own payload.
 * <p>
 * Applications such as Infinispan put the correlator header on their messages themselves, without {@code RpcDispatcher}.
 * The header's type and request id must cross versions unchanged, so that every reply is matched to its request.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
public final class Echo {

    // How long a caller waits for the responses.
    private static final long TIMEOUT = 10_000;

    // How often a caller checks whether every response arrived.
    private static final long INTERVAL = 10;

    // The correlator header is registered under the protocol id of `RequestCorrelator`.
    private static final short HEADER_ID = ClassConfigurator.getProtocolId(RequestCorrelator.class);

    // Applications that write the header themselves use correlator id 0.
    private static final short CORRELATOR_ID = 0;

    // The flags Infinispan sets on requests and on responses.
    private static final Message.Flag[] REQUEST_FLAGS = {
            Message.Flag.OOB, Message.Flag.NO_TOTAL_ORDER, Message.Flag.NO_FC
    };
    private static final Message.Flag[] RESPONSE_FLAGS = {
            Message.Flag.NO_FC, Message.Flag.OOB, Message.Flag.NO_TOTAL_ORDER
    };

    // A request id of 0 means no response is expected, so ids start at 1.
    private static final AtomicLong REQUEST_IDS = new AtomicLong(1);

    // The responses received so far for each request still waiting, by request id.
    private static final Map<Long, Map<Address, String>> PENDING = new ConcurrentHashMap<>();

    private Echo() { }

    /**
     * Returns an operation that lets the node answer requests and receive responses.
     * <p>
     * The node then handles every message itself, so the harness no longer counts the messages it receives.
     * Installing it again changes nothing.
     * </p>
     *
     * @return the operation.
     */
    public static JGroupsOperation<Void> install() {
        return new Install();
    }

    /**
     * Returns an operation that sends a request and waits for a response from every node it was sent to.
     * <p>
     * Without targets, the request is one multicast to every member, and the caller answers it too. With targets, the
     * caller sends one unicast per target, so the other members never receive it, and the caller answers only if it
     * is one of them.
     * </p>
     *
     * @param payload the payload of the request, which every receiver sends back.
     * @param targets the nodes to send the request to, or {@code null} for a multicast to every member.
     * @return the operation; its result holds the payload of each response, by node index. It fails if a receiver
     * does not answer in time, or the node does not know a target.
     * @throws IllegalArgumentException if {@code targets} is empty.
     */
    public static JGroupsOperation<Map<Integer, String>> call(String payload, Collection<JGroupsNodeDriver> targets) {
        if (targets != null && targets.isEmpty())
            throw new IllegalArgumentException("A request with payload " + payload + " needs at least one target");
        // Addresses cannot be serialized, so the nodes travel as indices.
        List<Integer> indices = targets == null ? null : targets.stream().map(JGroupsNodeDriver::index).toList();
        return new Call(payload, indices);
    }

    /**
     * Installs the handler on the node's channel.
     */
    private record Install() implements JGroupsOperation<Void> {

        @Override
        public Void apply(JGroupsNodeContext ctx) {
            ctx.channel().setUpHandler(new Handler(ctx.channel()));
            return null;
        }
    }

    /**
     * Multicasts a request and collects the responses.
     *
     * @param payload the payload of the request.
     * @param targets the indices of the nodes to send it to, or {@code null} for a multicast to every member.
     */
    private record Call(String payload, List<Integer> targets) implements JGroupsOperation<Map<Integer, String>> {

        @Override
        public Map<Integer, String> apply(JGroupsNodeContext ctx) throws Exception {
            JChannel channel = ctx.channel();
            List<Address> destinations = targets == null
                    ? channel.getView().getMembers()
                    : targets.stream().map(ctx::address).toList();
            long id = REQUEST_IDS.getAndIncrement();
            Map<Address, String> responses = new ConcurrentHashMap<>();

            // Registered before sending, so no response arrives before its request is known.
            PENDING.put(id, responses);
            try {
                if (targets == null) {
                    channel.send(request(null, id));
                } else {
                    for (Address destination : destinations) {
                        channel.send(request(destination, id));
                    }
                }
                Util.waitUntil(TIMEOUT, INTERVAL, () -> responses.keySet().containsAll(destinations),
                        () -> String.format("Request %d got responses from %s, list should be %s",
                                id, responses.keySet(), destinations));
            } finally {
                PENDING.remove(id);
            }

            Map<Integer, String> result = new HashMap<>();
            responses.forEach((address, value) -> result.put(ctx.index(address), value));
            return result;
        }

        /**
         * Creates the message of a request.
         *
         * @param destination the receiving member, or {@code null} for a multicast.
         * @param id          the id of the request.
         * @return the message, with the correlator header and the request flags.
         */
        private Message request(Address destination, long id) {
            return new BytesMessage(destination, payload.getBytes(StandardCharsets.UTF_8))
                    .putHeader(HEADER_ID, new RequestCorrelator.Header(RequestCorrelator.Header.REQ, id, CORRELATOR_ID))
                    .setFlag(REQUEST_FLAGS);
        }
    }

    /**
     * Answers requests with their own payload and records the responses to pending requests.
     * <p>
     * Runs on the threads that deliver messages, possibly several at once.
     * </p>
     */
    private static final class Handler implements UpHandler {
        private final JChannel channel;

        private Handler(JChannel channel) {
            this.channel = channel;
        }

        @Override
        public UpHandler setLocalAddress(Address a) {
            return this;
        }

        @Override
        public Object up(Event evt) {
            // The channel keeps the view itself.
            return null;
        }

        @Override
        public Object up(Message msg) {
            RequestCorrelator.Header header = msg.getHeader(HEADER_ID);
            // Messages without the header are not requests or responses.
            if (header == null)
                return null;

            switch (header.type) {
                case RequestCorrelator.Header.REQ -> reply(msg, header.requestId());
                case RequestCorrelator.Header.RSP -> {
                    Map<Address, String> responses = PENDING.get(header.requestId());
                    // A response that arrives after its caller stopped waiting is dropped.
                    if (responses != null) {
                        String content = new String(msg.getArray(), msg.getOffset(), msg.getLength(), StandardCharsets.UTF_8);
                        responses.put(msg.getSrc(), content);
                    }
                }
                default -> { }
            }
            return null;
        }

        /**
         * Sends the payload of a request back to its sender.
         *
         * @param request the request.
         * @param id      the id of the request, which the response names.
         * @throws IllegalStateException if the response cannot be sent.
         */
        private void reply(Message request, long id) {
            Message response = new BytesMessage(request.getSrc(), request.getArray(), request.getOffset(), request.getLength())
                    .putHeader(HEADER_ID, new RequestCorrelator.Header(RequestCorrelator.Header.RSP, id, CORRELATOR_ID))
                    .setFlag(RESPONSE_FLAGS);
            try {
                channel.send(response);
            } catch (Exception e) {
                throw new IllegalStateException("Failed to answer request " + id + " from " + request.getSrc(), e);
            }
        }
    }
}
