package org.jgroups.compatibility;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import org.jgroups.Message;
import org.jgroups.blocks.ResponseMode;
import org.jgroups.compatibility.internal.JGroupsClusterExtension;
import org.jgroups.compatibility.internal.dataset.Caller;
import org.jgroups.compatibility.operations.Rpc;
import org.jgroups.compatibility.operations.RpcRequest;
import org.jgroups.compatibility.operations.RpcResponse;
import org.jgroups.compatibility.samples.RpcCounterServer;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Verifies that RPCs through JGroups' {@code RpcDispatcher} work between JGroups versions.
 * <p>
 * An RPC carries a {@code MethodCall} with the method and its arguments, and the reply carries the return value or
 * the exception. Both travel with a {@code RequestCorrelator} header. The calls go to a {@link RpcCounterServer} on every
 * node, whose total shows how many calls each node ran.
 * </p>
 * <p>
 * The cluster has four nodes. Indices 0 and 2 run the version given by {@code -Djgroups.cluster.from}, and indices 1
 * and 3 the version given by {@code -Djgroups.cluster.to}. Every test runs once with a caller on each version, and
 * the callees run both versions.
 * </p>
 * <p>
 * A node that runs an {@code RpcDispatcher} receives only RPCs, so the tests check responses and totals, never the
 * harness's message counts.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
final class RpcDispatcherTest {

    @RegisterExtension
    static final JGroupsClusterExtension CLUSTER = new JGroupsClusterExtension(() ->
            JGroupsClusterBuilder.configuration(JGroupsConfiguration.asDefault(JGroupsConfiguration.DEFAULT_STACK))
                    .version(JGroupsVersion.from())
                    .size(1)
                    .build());

    /**
     * Adds and starts three nodes, so that indices 0 and 2 run the older version and indices 1 and 3 the newer, then
     * installs a counter server on every node.
     *
     * @param cluster the cluster started on the older release, with one node.
     */
    @BeforeAll
    static void addNodes(JGroupsClusterDriver cluster) {
        cluster.add(JGroupsVersion.to()).start();
        cluster.add(JGroupsVersion.from()).start();
        cluster.add(JGroupsVersion.to()).start();
        for (int i = 0; i < cluster.size(); i++) {
            cluster.node(i).execute(Rpc.install(RpcCounterServer.class));
        }
    }

    /**
     * Verifies that a call to every member runs on each of them and returns each one's result.
     * <p>
     * With no targets, the request goes to every member, the caller included, and the caller waits for all
     * responses. Each member adds to its own total and returns it.
     * </p>
     *
     * @param caller  the version of the node that calls.
     * @param cluster the cluster with two nodes on each version.
     * @throws AssertionError if a member did not answer, or did not run the call exactly once.
     */
    @ParameterizedTest
    @EnumSource(Caller.class)
    void testCallToAllMembersReturnsEveryResult(Caller caller, JGroupsClusterDriver cluster) {
        JGroupsNodeDriver node = caller.node(cluster);
        // The cluster lives through every test, so totals are compared with their values before.
        Map<Integer, Long> before = totals(node);

        RpcRequest add = RpcRequest.method("add").parameter(long.class, 1L);
        Map<Integer, RpcResponse<Long>> responses = node.execute(Rpc.call(add));

        // Every member, the caller included, ran the call once and returned its new total.
        Map<Integer, Long> expected = new HashMap<>();
        before.forEach((index, total) -> expected.put(index, total + 1));
        assertThat(values(responses))
                .as("totals returned to %s", node)
                .isEqualTo(expected);
        assertThat(totals(node))
                .as("totals of every member after the call from %s", node)
                .isEqualTo(expected);
    }

    /**
     * Verifies that a call to some members runs only on them and returns only their results.
     * <p>
     * The targets are the two nodes at indices 2 and 3, one on each version, and the caller is not one of them. The
     * request goes to each target on its own, so the other members never see it.
     * </p>
     *
     * @param caller  the version of the node that calls.
     * @param cluster the cluster with two nodes on each version.
     * @throws AssertionError if a target did not answer or did not run the call exactly once, or another member ran
     *                        it.
     */
    @ParameterizedTest
    @EnumSource(Caller.class)
    void testCallToSomeMembersRunsOnlyOnThem(Caller caller, JGroupsClusterDriver cluster) {
        JGroupsNodeDriver node = caller.node(cluster);
        List<JGroupsNodeDriver> targets = List.of(cluster.node(2), cluster.node(3));
        Map<Integer, Long> before = totals(node);

        RpcRequest add = RpcRequest.method("add").parameter(long.class, 1L).targets(targets);
        Map<Integer, RpcResponse<Long>> responses = node.execute(Rpc.call(add));

        // Only the targets ran the call and answered.
        Map<Integer, Long> expected = new HashMap<>(before);
        for (JGroupsNodeDriver target : targets) {
            expected.put(target.index(), before.get(target.index()) + 1);
        }
        assertThat(values(responses))
                .as("totals returned to %s", node)
                .isEqualTo(Map.of(2, expected.get(2), 3, expected.get(3)));
        assertThat(totals(node))
                .as("totals of every member after the call from %s to %s", node, targets)
                .isEqualTo(expected);
    }

    /**
     * Verifies that a call with the {@code OOB} and {@code NO_FC} flags runs on every member and returns each one's
     * result.
     * <p>
     * The request carries the flags, and each reply copies them from the request, so both directions cross versions
     * with the flags set. A member delivers such a request without ordering it against other messages, and
     * without flow control.
     * </p>
     *
     * @param caller  the version of the node that calls.
     * @param cluster the cluster with two nodes on each version.
     * @throws AssertionError if a member did not answer, or did not run the call exactly once.
     */
    @ParameterizedTest
    @EnumSource(Caller.class)
    void testCallWithFlagsReturnsEveryResult(Caller caller, JGroupsClusterDriver cluster) {
        JGroupsNodeDriver node = caller.node(cluster);
        Map<Integer, Long> before = totals(node);

        RpcRequest add = RpcRequest.method("add").parameter(long.class, 1L)
                .flags(Message.Flag.OOB, Message.Flag.NO_FC);
        Map<Integer, RpcResponse<Long>> responses = node.execute(Rpc.call(add));

        Map<Integer, Long> expected = new HashMap<>();
        before.forEach((index, total) -> expected.put(index, total + 1));
        assertThat(values(responses))
                .as("totals returned to %s", node)
                .isEqualTo(expected);
        assertThat(totals(node))
                .as("totals of every member after the call from %s", node)
                .isEqualTo(expected);
    }

    /**
     * Verifies that a call that expects no responses still runs on every member.
     * <p>
     * The request tells each member not to reply, so the caller returns without responses, and the call shows only in
     * the totals, once every member has run it.
     * </p>
     *
     * @param caller  the version of the node that calls.
     * @param cluster the cluster with two nodes on each version.
     * @throws AssertionError if the caller received a response, or a member did not run the call exactly once.
     */
    @ParameterizedTest
    @EnumSource(Caller.class)
    void testCallWithoutResponsesRunsOnEveryMember(Caller caller, JGroupsClusterDriver cluster) {
        JGroupsNodeDriver node = caller.node(cluster);
        Map<Integer, Long> before = totals(node);

        RpcRequest add = RpcRequest.method("add").parameter(long.class, 1L).mode(ResponseMode.GET_NONE);
        Map<Integer, RpcResponse<Long>> responses = node.execute(Rpc.call(add));

        assertThat(responses)
                .as("responses to %s", node)
                .isEmpty();
        Map<Integer, Long> expected = new HashMap<>();
        before.forEach((index, total) -> expected.put(index, total + 1));
        // The caller does not wait for the members to run the call.
        await().untilAsserted(() -> assertThat(totals(node))
                .as("totals of every member after the call from %s", node)
                .isEqualTo(expected));
    }

    /**
     * Verifies that a call to every member but some never runs on the excluded ones.
     * <p>
     * The request goes to every member in one multicast that lists the excluded members, and each excluded member
     * drops it on receipt. The excluded members are the nodes at indices 2 and 3, one on each version, so each must
     * read the list sent by the caller's version. The caller is not excluded, so it runs the call as well.
     * </p>
     *
     * @param caller  the version of the node that calls.
     * @param cluster the cluster with two nodes on each version.
     * @throws AssertionError if a member that is not excluded did not answer or did not run the call exactly once, or
     *                        an excluded member answered or ran it.
     */
    @ParameterizedTest
    @EnumSource(Caller.class)
    void testCallExcludingSomeMembersSkipsThem(Caller caller, JGroupsClusterDriver cluster) {
        JGroupsNodeDriver node = caller.node(cluster);
        List<JGroupsNodeDriver> excluded = List.of(cluster.node(2), cluster.node(3));
        Map<Integer, Long> before = totals(node);

        RpcRequest add = RpcRequest.method("add").parameter(long.class, 1L).excluded(excluded);
        Map<Integer, RpcResponse<Long>> responses = node.execute(Rpc.call(add));

        // Only the members that are not excluded ran the call and answered.
        Map<Integer, Long> expected = new HashMap<>(before);
        expected.put(0, before.get(0) + 1);
        expected.put(1, before.get(1) + 1);
        assertThat(values(responses))
                .as("totals returned to %s", node)
                .isEqualTo(Map.of(0, expected.get(0), 1, expected.get(1)));
        assertThat(totals(node))
                .as("totals of every member after the call from %s excluding %s", node, excluded)
                .isEqualTo(expected);
    }

    /**
     * Verifies that an exception thrown by a method on every member comes back to the caller from each of them.
     * <p>
     * A member that throws replies with the exception instead of a value, so the caller must read the reply of
     * another version as a failure, with the exception's type and message.
     * </p>
     *
     * @param caller  the version of the node that calls.
     * @param cluster the cluster with two nodes on each version.
     * @throws AssertionError if a member did not answer, or its answer is not the exception it threw.
     */
    @ParameterizedTest
    @EnumSource(Caller.class)
    void testCallThatThrowsReturnsEveryFailure(Caller caller, JGroupsClusterDriver cluster) {
        JGroupsNodeDriver node = caller.node(cluster);
        String message = "call from " + node;

        RpcRequest fail = RpcRequest.method("fail").parameter(String.class, message);
        Map<Integer, RpcResponse<Void>> responses = node.execute(Rpc.call(fail));

        assertThat(responses)
                .as("members that answered %s", node)
                .hasSize(cluster.size());
        responses.forEach((index, response) -> {
            assertThat(response)
                    .as("response of node %d", index)
                    .isInstanceOfSatisfying(RpcResponse.Failure.class, failure -> {
                        assertThat(failure.type()).isEqualTo(IllegalArgumentException.class.getName());
                        assertThat(failure.message()).isEqualTo(message);
                    });
        });
    }

    /**
     * Returns the total of every member, read through a call to all of them.
     * <p>
     * Reading a total does not change it, so it leaves the counts of the test unchanged.
     * </p>
     *
     * @param caller the node that calls.
     * @return each member's total, by node index.
     * @throws AssertionError if a member did not answer.
     */
    private static Map<Integer, Long> totals(JGroupsNodeDriver caller) {
        Map<Integer, RpcResponse<Long>> responses = caller.execute(Rpc.call(RpcRequest.method("total")));
        return values(responses);
    }

    /**
     * Returns the values of responses that must all be successful.
     *
     * @param responses the responses, by node index.
     * @param <T>       the type of the values.
     * @return the value of each response, by node index.
     * @throws AssertionError if a response is a failure.
     */
    private static <T> Map<Integer, T> values(Map<Integer, RpcResponse<T>> responses) {
        Map<Integer, T> values = new HashMap<>();
        responses.forEach((index, response) -> {
            assertThat(response)
                    .as("response of node %d", index)
                    .isInstanceOf(RpcResponse.Success.class);
            values.put(index, ((RpcResponse.Success<T>) response).value());
        });
        return values;
    }
}
