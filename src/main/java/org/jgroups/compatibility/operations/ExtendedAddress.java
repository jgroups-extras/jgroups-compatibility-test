package org.jgroups.compatibility.operations;

import org.jgroups.Address;
import org.jgroups.JChannel;
import org.jgroups.View;
import org.jgroups.compatibility.JGroupsNodeContext;
import org.jgroups.compatibility.JGroupsOperation;
import org.jgroups.stack.AddressGenerator;
import org.jgroups.util.ExtendedUUID;
import org.jgroups.util.Util;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Operations on {@code ExtendedUUID} addresses, which carry keys and values next to the UUID.
 * <p>
 * The keys travel with the address in every message that holds it, such as discovery responses, join requests and
 * views, so every version must write and read them the same way.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
public final class ExtendedAddress {

    private ExtendedAddress() { }

    /**
     * Returns an operation that takes the node out of the cluster, so that it gets an address with the given keys
     * when it {@linkplain #rejoin(String) rejoins}.
     * <p>
     * The node leaves gracefully, so the other members see a view without it. It keeps its logical name, so the
     * harness still knows it by the same index once it rejoins. Until then, the node has no view and must not be
     * asked for one.
     * </p>
     * <p>
     * A node that rejoins a running cluster can miss the coordinator in discovery and start a cluster of its own,
     * which only a merge heals. To give several nodes new addresses without a merge, let all of them leave before
     * any rejoins.
     * </p>
     *
     * @param keys the values of the address's keys, by key, each at most 255 bytes in UTF-8.
     * @return the operation; its result is the name of the cluster the node left, to pass to {@link #rejoin(String)}.
     */
    public static JGroupsOperation<String> leave(Map<String, String> keys) {
        return new Leave(Map.copyOf(keys));
    }

    /**
     * Returns an operation that connects a node that {@linkplain #leave(Map) left} to the given cluster again.
     * <p>
     * The operation returns once the node has joined. A node that discovers no member becomes the first member of a
     * new cluster.
     * </p>
     *
     * @param cluster the name of the cluster, as {@link #leave(Map)} returned it.
     * @return the operation; it fails if the node cannot connect.
     */
    public static JGroupsOperation<Void> rejoin(String cluster) {
        return new Rejoin(cluster);
    }

    /**
     * Returns an operation that reads the given keys from the address of every member of the node's view.
     *
     * @param keys the keys to read.
     * @return the operation; its result holds, by member index, the value of every given key the member's address
     * has. A member whose address has none of them maps to an empty map.
     */
    public static JGroupsOperation<Map<Integer, Map<String, String>>> members(Collection<String> keys) {
        return new Members(List.copyOf(keys));
    }

    /**
     * Leaves the cluster, so that the next connect gives the node an address that holds the given keys.
     *
     * @param keys the values of the address's keys, by key.
     */
    private record Leave(Map<String, String> keys) implements JGroupsOperation<String> {

        @Override
        public String apply(JGroupsNodeContext ctx) {
            JChannel channel = ctx.channel();
            // A disconnect clears the cluster name, so it is read first.
            String cluster = channel.getClusterName();

            // Every connect generates a new address, and a disconnect keeps the logical name.
            channel.disconnect();
            channel.addAddressGenerator(new AddressGenerator() {
                @Override
                public Address generateAddress() {
                    return generateAddress(null);
                }

                @Override
                public Address generateAddress(String name) {
                    ExtendedUUID address = ExtendedUUID.randomUUID(name);
                    keys.forEach((k, v) -> address.put(k, Util.stringToBytes(v)));
                    return address;
                }
            });
            return cluster;
        }
    }

    /**
     * Connects the node to the cluster it left.
     *
     * @param cluster the name of the cluster.
     */
    private record Rejoin(String cluster) implements JGroupsOperation<Void> {

        @Override
        public Void apply(JGroupsNodeContext ctx) throws Exception {
            ctx.channel().connect(cluster);
            return null;
        }
    }

    /**
     * Reads keys from the address of every member.
     *
     * @param keys the keys to read.
     */
    private record Members(List<String> keys) implements JGroupsOperation<Map<Integer, Map<String, String>>> {

        @Override
        public Map<Integer, Map<String, String>> apply(JGroupsNodeContext ctx) {
            View view = ctx.channel().getView();
            Map<Integer, Map<String, String>> result = new HashMap<>();
            for (Address address : view.getMembers()) {
                Map<String, String> values = new HashMap<>();
                // An address without keys is a plain UUID.
                if (address instanceof ExtendedUUID extended) {
                    for (String key : keys) {
                        byte[] value = extended.get(key);
                        if (value != null)
                            values.put(key, Util.bytesToString(value));
                    }
                }
                result.put(ctx.index(address), values);
            }
            return result;
        }
    }
}
