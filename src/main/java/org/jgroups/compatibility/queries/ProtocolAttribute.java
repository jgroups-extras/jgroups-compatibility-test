package org.jgroups.compatibility.queries;

import org.jgroups.compatibility.JGroupsQuery;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import javax.management.MBeanServerConnection;
import javax.management.ObjectName;

/**
 * Queries that read the attributes a node's protocols expose in JMX.
 *
 * <p>
 * Stacks hold different protocols for the same role, such as {@code NAKACK2} in {@code stacks/tcp.xml} and
 * {@code NAKACK4} in {@code stacks/tcp-new.xml}. A query names every candidate and reads from the one the node's
 * stack holds, so a test runs unchanged on every stack.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
public final class ProtocolAttribute {

    private ProtocolAttribute() { }

    /**
     * Returns a query that reads a numeric attribute of the one candidate protocol the node's stack holds.
     *
     * @param attribute the attribute's name in JMX, for example {@code xmit_reqs_sent}.
     * @param protocols the simple names of the candidate protocols, for example {@code NAKACK2} and {@code NAKACK4}.
     * @return the query; it fails if the node holds none or more than one of the candidates, or if the protocol has
     * no numeric attribute with that name.
     * @throws IllegalArgumentException if no candidate protocol is given.
     */
    public static JGroupsQuery<Long> number(String attribute, String ... protocols) {
        Objects.requireNonNull(attribute, "attribute");
        if (protocols.length == 0)
            throw new IllegalArgumentException("No candidate protocol for attribute " + attribute);
        return new NumberAttribute(attribute, List.of(protocols));
    }

    /**
     * Reads a numeric attribute from the one candidate protocol that is registered.
     *
     * @param attribute the attribute's name in JMX.
     * @param protocols the simple names of the candidate protocols.
     */
    private record NumberAttribute(String attribute, List<String> protocols) implements JGroupsQuery<Long> {

        @Override
        public Long apply(MBeanServerConnection connection, String cluster) throws Exception {
            List<ObjectName> registered = new ArrayList<>();
            for (String protocol : protocols) {
                ObjectName name = new ObjectName(String.format("%s:type=protocol,cluster=%s,protocol=%s",
                        JMX_DOMAIN, ObjectName.quote(cluster), protocol));
                if (connection.isRegistered(name))
                    registered.add(name);
            }

            if (registered.size() != 1)
                throw new IllegalStateException(String.format("Expected exactly one of %s in cluster %s, found %s",
                        protocols, cluster, registered));

            ObjectName name = registered.getFirst();

            // JGroups returns null for an attribute the protocol does not expose, instead of throwing.
            // Counters such as xmit_reqs_sent come back as their LongAdder, which is a Number.
            Object value = connection.getAttribute(name, attribute);
            if (!(value instanceof Number number))
                throw new IllegalStateException(String.format("%s has no numeric attribute %s, found %s",
                        name, attribute, value));
            return number.longValue();
        }
    }
}
