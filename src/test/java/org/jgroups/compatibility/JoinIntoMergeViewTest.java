package org.jgroups.compatibility;

import static org.testng.Assert.assertEquals;

import org.jgroups.compatibility.operations.Digests;
import org.jgroups.compatibility.operations.Drop;
import org.jgroups.compatibility.operations.InstallView;
import org.jgroups.compatibility.operations.Sequence;
import org.jgroups.protocols.pbcast.GMS;
import org.jgroups.util.Util;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/**
 * Verifies that a node on a newer version joins a cluster on an older release while that cluster has a MergeView
 * installed. The newer version is the one given by {@code -Djgroups.cluster.to}.
 *
 * <p>
 * When a joiner retries its join request after it missed the first response, the coordinator answers with its current
 * view. If that view is a MergeView, the join response carries a MergeView, which the versions before and after
 * JGRP-3033 (5.5.7) write differently. A mixed cluster across that change cannot complete the join correctly: the
 * joiner either fails to read the response and never joins, or reads a view or digest that differs from what the
 * members have, without any error being logged.
 * </p>
 *
 * <p>
 * The test reproduces the interleaving of {@code JoinRspMergeViewTest2} across versions: the coordinator drops its
 * first join response, the members install a MergeView that already contains the joiner, and the joiner's retry then
 * receives that MergeView.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
@Test
public class JoinIntoMergeViewTest {

    // Long enough for a joiner that cannot read the join response to use all its join attempts (GMS's
    // max_join_attempts=10 times join_timeout=2000 in stacks/default-tcp.xml) and give up as a cluster of its own
    private static final long JOIN_TIMEOUT = 60_000;
    private static final long AGREEMENT_TIMEOUT = 10_000;

    // Built in startCluster(): TestNG instantiates every class of a scanned package, also in suites that select none
    // of its methods, and resolving the version there would fail those suites or hide the error's message
    private JGroupsClusterDriver cluster;

    /**
     * Starts a cluster of two nodes on the older release before any test method runs.
     */
    @BeforeClass
    void startCluster() {
        cluster = JGroupsClusterBuilder.configuration("stacks/default-tcp.xml")
                .version(JGroupsVersion.from())
                .size(2)
                .build();
        cluster.start();
    }

    /**
     * Stops every node the test class started, also when a test method failed.
     */
    @AfterClass(alwaysRun = true)
    void stopCluster() {
        if (cluster != null)
            cluster.stop();
    }

    /**
     * Verifies that a node on the newer version joins older members that have a MergeView installed.
     * <p>
     * Once the joiner's start returns, every node must have the same view: the MergeView, with the older coordinator
     * first and the joiner as a member. A joiner that cannot read the join response never reaches that view, and one
     * that misreads it ends with a view the other members do not have.
     * </p>
     *
     * @throws Exception if the coordinator never answers the join request, or the joiner does not finish its start in
     *                   time.
     */
    public void testNewNodeJoinsOldMergeView() throws Exception {
        JGroupsNodeDriver coordinator = cluster.node(0);
        JGroupsNodeDriver member = cluster.node(1);

        // The joiner misses the first join response and has to retry its join request
        coordinator.execute(Drop.down(GMS.class, "JOIN_RSP"));

        JGroupsNodeDriver joiner = cluster.add(JGroupsVersion.to());
        // start() returns only once the join completed, which needs the steps below
        CompletableFuture<Void> join = CompletableFuture.runAsync(joiner::start);

        // A dropped response means the members already installed a view that contains the joiner
        Util.waitUntil(10_000, 100,
                       () -> coordinator.execute(Drop.dropped()) > 0,
                       () -> coordinator + " never answered the join request of " + joiner);

        JGroupsOperation<Void> mergeView = InstallView.merge(coordinator.index(), member.index(), joiner.index());
        member.execute(mergeView);
        // In one call, so the joiner's retry cannot reach the coordinator between the two steps
        coordinator.execute(Sequence.of(mergeView, Drop.clear()));

        join.get(JOIN_TIMEOUT, TimeUnit.MILLISECONDS);

        JGroupsView view = coordinator.view();
        assertEquals(member.view(), view, member + " disagrees with " + coordinator + " on the view");
        assertEquals(joiner.view(), view, joiner + " disagrees with " + coordinator + " on the view");
        assertEquals(view.members().stream().map(JGroupsView.Member::index).toList(),
                     List.of(coordinator.index(), member.index(), joiner.index()),
                     "unexpected members in " + view);
    }

    /**
     * Verifies that every node has the same digest after the joiner joined the MergeView.
     * <p>
     * The join response also carries the digest the joiner starts from: the highest message it must consider delivered
     * from each member. A joiner that misreads it waits for messages that were never sent, or discards new ones as
     * already delivered, without logging anything. Only comparing the digests of all nodes shows it.
     * </p>
     *
     * @throws Exception if the nodes do not agree on the digest in time.
     */
    @Test(dependsOnMethods = "testNewNodeJoinsOldMergeView")
    public void testNodesAgreeOnDigestAfterJoin() throws Exception {
        List<JGroupsNodeDriver> nodes = IntStream.range(0, cluster.size()).mapToObj(cluster::node).toList();

        // Digests differ while messages are in flight, so only a difference that lasts fails
        Util.waitUntil(AGREEMENT_TIMEOUT, 100,
                       () -> nodes.stream().map(node -> node.execute(Digests.read())).distinct().count() == 1,
                       () -> nodes.stream()
                               .map(node -> String.format("%s%n  view:   %s%n  digest: %s", node, node.view(), node.execute(Digests.read())))
                               .collect(Collectors.joining(System.lineSeparator(),
                                                           "nodes disagree on the digest:" + System.lineSeparator(), "")));
    }
}
