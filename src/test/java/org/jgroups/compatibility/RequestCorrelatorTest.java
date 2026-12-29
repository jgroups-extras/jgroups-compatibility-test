package org.jgroups.compatibility;

import static org.assertj.core.api.Assertions.assertThat;
import static org.jgroups.compatibility.internal.TestUtil.awaitView;

import org.jgroups.compatibility.internal.JGroupsClusterExtension;
import org.jgroups.compatibility.internal.dataset.Caller;
import org.jgroups.compatibility.operations.Echo;
import org.jgroups.compatibility.operations.ExtendedAddress;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Verifies that requests and responses with a {@code RequestCorrelator} header on plain messages, between members
 * with {@code ExtendedUUID} addresses, work between JGroups versions.
 * <p>
 * An application can skip {@code RpcDispatcher}, give its nodes addresses that carry keys and values of its own, and
 * put the correlator header on its messages itself, as Infinispan does. A change to either breaks a rolling upgrade
 * of such an application, even when calls through {@code RpcDispatcher} still work.
 * </p>
 * <p>
 * The cluster has four nodes. Indices 0 and 2 run the version given by {@code -Djgroups.cluster.from}, and indices 1
 * and 3 the version given by {@code -Djgroups.cluster.to}.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
final class RequestCorrelatorTest {

    // How long the nodes have to agree on a view after rejoining with their new addresses.
    private static final Duration VIEW_TIMEOUT = Duration.ofSeconds(30);

    // How many requests one node has waiting at once.
    private static final int CONCURRENT_REQUESTS = 10;

    // How long a request has to get every response.
    // It is longer than the timeout of the call inside the node, so a missing response fails there first.
    private static final Duration CALL_TIMEOUT = Duration.ofSeconds(30);

    @RegisterExtension
    static final JGroupsClusterExtension CLUSTER = new JGroupsClusterExtension(() ->
            JGroupsClusterBuilder.configuration(JGroupsConfiguration.asDefault(JGroupsConfiguration.DEFAULT_STACK))
                    .version(JGroupsVersion.from())
                    .size(1)
                    .build());

    /**
     * Adds and starts three nodes, so that indices 0 and 2 run the older version and indices 1 and 3 the newer, then
     * gives every node an address with keys and a handler that answers requests with a correlator header.
     *
     * @param cluster the cluster started on the older release, with one node.
     * @throws org.awaitility.core.ConditionTimeoutException if the nodes that rejoined do not agree on a view with all
     *                                                       of them, in the order they rejoined.
     */
    @BeforeAll
    static void addNodes(JGroupsClusterDriver cluster) {
        cluster.add(JGroupsVersion.to()).start();
        cluster.add(JGroupsVersion.from()).start();
        cluster.add(JGroupsVersion.to()).start();

        // A node that rejoins a running cluster can miss the coordinator and start a cluster of its own, which only a
        // merge heals. So every node leaves before any rejoins, the coordinator last.
        String name = null;
        for (int i = cluster.size() - 1; i >= 0; i--) {
            JGroupsNodeDriver node = cluster.node(i);
            name = node.execute(ExtendedAddress.leave(keys(node)));
        }

        // The nodes rejoin one at a time, as they start, and each joins the cluster the nodes before it formed.
        List<JGroupsNodeDriver> members = new ArrayList<>();
        for (int i = 0; i < cluster.size(); i++) {
            JGroupsNodeDriver node = cluster.node(i);
            node.execute(ExtendedAddress.rejoin(name));
            members.add(node);
            awaitView(members, VIEW_TIMEOUT);
        }
        for (JGroupsNodeDriver member : members) {
            member.execute(Echo.install());
        }
    }

    /**
     * Verifies that every node reads the keys of every member's address as that member set them.
     * <p>
     * The addresses travel in discovery, join requests and views, so each node must read the extended addresses
     * written by both versions.
     * </p>
     *
     * @param cluster the cluster with two nodes on each version.
     * @throws AssertionError if a node reads a member's address without its keys or with other values.
     */
    @Test
    void testEveryNodeReadsTheKeysOfEveryAddress(JGroupsClusterDriver cluster) {
        Map<Integer, Map<String, String>> expected = new HashMap<>();
        for (int i = 0; i < cluster.size(); i++) {
            expected.put(i, keys(cluster.node(i)));
        }

        for (int i = 0; i < cluster.size(); i++) {
            JGroupsNodeDriver node = cluster.node(i);
            assertThat(node.execute(ExtendedAddress.members(keys(node).keySet())))
                    .as("keys of every member's address read by %s", node)
                    .isEqualTo(expected);
        }
    }

    /**
     * Verifies that a multicast request gets a response from every member, the caller included.
     * <p>
     * The request is a plain message with a correlator header of its own, and each member replies with a header that
     * names the same request, so the caller must match the replies of both versions to its request.
     * </p>
     *
     * @param caller  the version of the node that sends the request.
     * @param cluster the cluster with two nodes on each version.
     * @throws AssertionError if a member did not reply, or replied with another payload.
     */
    @ParameterizedTest
    @EnumSource(Caller.class)
    void testMulticastRequestGetsAResponseFromEveryMember(Caller caller, JGroupsClusterDriver cluster) {
        JGroupsNodeDriver node = caller.node(cluster);
        String payload = "multicast from " + node;

        Map<Integer, String> responses = node.execute(Echo.call(payload, null));

        // Every member echoes the payload of the request it answers.
        Map<Integer, String> expected = new HashMap<>();
        for (int i = 0; i < cluster.size(); i++) {
            expected.put(i, payload);
        }
        assertThat(responses)
                .as("responses to the multicast from %s", node)
                .isEqualTo(expected);
    }

    /**
     * Verifies that a request sent to some members gets a response from each of them alone.
     * <p>
     * The caller sends one unicast per target, the way Infinispan sends to several targets. The targets are the
     * nodes at indices 2 and 3, one on each version, and the caller is not one of them.
     * </p>
     *
     * @param caller  the version of the node that sends the request.
     * @param cluster the cluster with two nodes on each version.
     * @throws AssertionError if a target did not reply or replied with another payload, or another member replied.
     */
    @ParameterizedTest
    @EnumSource(Caller.class)
    void testUnicastRequestsGetAResponseFromEveryTarget(Caller caller, JGroupsClusterDriver cluster) {
        JGroupsNodeDriver node = caller.node(cluster);
        List<JGroupsNodeDriver> targets = List.of(cluster.node(2), cluster.node(3));
        String payload = "unicast from " + node;

        Map<Integer, String> responses = node.execute(Echo.call(payload, targets));

        assertThat(responses)
                .as("responses to the unicasts from %s to %s", node, targets)
                .isEqualTo(Map.of(2, payload, 3, payload));
    }

    /**
     * Verifies that concurrent requests from one node each get back the responses to that request alone.
     * <p>
     * The caller has several requests waiting at once, each with a payload of its own. A member that replies with
     * another request's id makes the caller collect a payload under the wrong request, so each request must get back
     * only its own payload from every member.
     * </p>
     *
     * @param caller  the version of the node that sends the requests.
     * @param cluster the cluster with two nodes on each version.
     * @throws AssertionError if a request misses a response, gets another request's payload, or does not complete in
     *                        time.
     */
    @ParameterizedTest
    @EnumSource(Caller.class)
    void testConcurrentRequestsEachGetTheirOwnResponses(Caller caller, JGroupsClusterDriver cluster) {
        JGroupsNodeDriver node = caller.node(cluster);

        // Each call blocks until every member replies, so each runs on a thread of its own.
        // The pool has a thread per request, as the common pool may have fewer and run the calls one after another.
        try (ExecutorService threads = Executors.newFixedThreadPool(CONCURRENT_REQUESTS)) {
            Map<String, CompletableFuture<Map<Integer, String>>> calls = new HashMap<>();
            for (int i = 0; i < CONCURRENT_REQUESTS; i++) {
                String payload = "request " + i + " from " + node;
                calls.put(payload, CompletableFuture.supplyAsync(() -> node.execute(Echo.call(payload, null)), threads));
            }

            calls.forEach((payload, call) -> {
                Map<Integer, String> expected = new HashMap<>();
                for (int i = 0; i < cluster.size(); i++) {
                    expected.put(i, payload);
                }
                assertThat(call)
                        .as("responses to %s", payload)
                        .succeedsWithin(CALL_TIMEOUT)
                        .isEqualTo(expected);
            });
        }
    }

    /**
     * Returns the keys of a node's address.
     * <p>
     * JGroups gives the keys no meaning, so any names do. One key is the same on every node and the other is the
     * node's own, so a node that reads the wrong member's keys fails the comparison.
     * </p>
     *
     * @param node the node.
     * @return the values of the address's keys, by key.
     */
    private static Map<String, String> keys(JGroupsNodeDriver node) {
        return Map.of(
                "cluster", "compatibility",
                "node", "node-" + node.index());
    }
}
