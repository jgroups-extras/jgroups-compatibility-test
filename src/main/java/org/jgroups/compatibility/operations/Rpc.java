package org.jgroups.compatibility.operations;

import org.jgroups.Address;
import org.jgroups.blocks.MethodCall;
import org.jgroups.blocks.RequestOptions;
import org.jgroups.blocks.RpcDispatcher;
import org.jgroups.compatibility.JGroupsNodeContext;
import org.jgroups.compatibility.JGroupsOperation;
import org.jgroups.util.Rsp;
import org.jgroups.util.RspList;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

public final class Rpc {

    // How long a caller waits for the responses.
    private static final long TIMEOUT = 10_000;

    // A node JVM has one channel, so this holds the one dispatcher.
    // Installation sets it temporarily to a different object to register the dispatcher internally.
    private static final AtomicReference<Object> DISPATCHER = new AtomicReference<>(null);

    private Rpc() { }

    /**
     * Returns an operation that lets the node take part in RPCs, served by a new instance of the given class.
     *
     * @param server a public class with a public constructor without parameters, available on the node.
     * @return the operation; it does nothing on a node that already takes part, and fails if the class cannot be
     * created on the node.
     */
    public static JGroupsOperation<Void> install(Class<?> server) {
        return new Install(server.getName());
    }

    /**
     * Returns an operation that calls a method on the request's targets, or on every member, and waits for all
     * responses.
     * <p>
     * Without targets, the caller is a member too, so it runs the call as well.
     * </p>
     *
     * @param request the method, its parameters and its targets.
     * @param <T>     the type of the value the method returns.
     * @return the operation; its result holds the response of every node that answered, by node index. It fails if
     * the node does not take part in RPCs, or does not know a target.
     */
    public static <T> JGroupsOperation<Map<Integer, RpcResponse<T>>> call(RpcRequest request) {
        return new Call<>(request);
    }

    /**
     * Creates the node's dispatcher, unless it has one.
     *
     * @param server the class name of the server object.
     */
    private record Install(String server) implements JGroupsOperation<Void> {

        @Override
        public Void apply(JGroupsNodeContext ctx) throws Exception {
            // Installs a dispatcher only once for a channel.
            // This method is running in the forked JVM of each member of the cluster.
            try {
                if (DISPATCHER.compareAndSet(null, ctx.channel())) {
                    // The RPC server **MUST** have a public empty constructor.
                    Object instance = Class.forName(server).getConstructor().newInstance();
                    DISPATCHER.set(new RpcDispatcher(ctx.channel(), instance));
                }
            } catch (Exception e) {
                DISPATCHER.set(null);
                throw e;
            }
            return null;
        }
    }

    /**
     * Calls a method on every member.
     *
     * @param request the method and its parameters.
     * @param <T>     the type of the value the method returns.
     */
    private record Call<T>(RpcRequest request) implements JGroupsOperation<Map<Integer, RpcResponse<T>>> {

        @Override
        public Map<Integer, RpcResponse<T>> apply(JGroupsNodeContext ctx) throws Exception {
            RpcDispatcher dispatcher = dispatcher(ctx);
            MethodCall call = new MethodCall(request.method(), request.values(), request.types());
            // Without targets (= null), the call is one multicast for the view members.
            // With a defined target, anycast sends it to the specific nodes alone.
            List<Address> destinations = request.targets() == null
                    ? null
                    : request.targets().stream().map(ctx::address).toList();
            RequestOptions options = new RequestOptions(request.mode(), TIMEOUT)
                    .anycasting(destinations != null)
                    .flags(request.flags());

            // The excluded members drop the request themselves, and the caller does not wait for them.
            if (!request.excluded().isEmpty())
                options.exclusionList(request.excluded().stream().map(ctx::address).toArray(Address[]::new));

            RspList<T> responses = dispatcher.callRemoteMethods(destinations, call, options);

            // A call that waits for no response returns null.
            if (responses == null)
                return Map.of();

            Map<Integer, RpcResponse<T>> result = new HashMap<>();
            for (Map.Entry<Address, Rsp<T>> entry : responses.entrySet()) {
                Rsp<T> response = entry.getValue();

                // A member that did not answer has no response.
                if (!response.wasReceived())
                    continue;

                RpcResponse<T> rr = response.hasException()
                        ? RpcResponse.failure(response.getException())
                        : RpcResponse.success(response.getValue());
                result.put(ctx.index(entry.getKey()), rr);
            }
            return result;
        }

        /**
         * Returns the dispatcher of a node.
         *
         * @param ctx the node.
         * @return the dispatcher.
         * @throws IllegalStateException if the node does not take part in RPCs.
         */
        private static RpcDispatcher dispatcher(JGroupsNodeContext ctx) {
            Object obj = DISPATCHER.get();

            // There is an object, but it is the temporary mark until registration is finished.
            // If it is null, we throw because no installation is undergoing.
            while (!(obj instanceof RpcDispatcher rpc)) {
                obj =  DISPATCHER.get();
                if (obj == null)
                    throw new IllegalStateException(ctx.channel().getName() + " has no RPC server, run Rpc.install first");

                Thread.yield();
            }

            return rpc;
        }
    }
}
