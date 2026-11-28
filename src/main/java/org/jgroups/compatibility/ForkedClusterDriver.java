package org.jgroups.compatibility;

import org.jgroups.util.Util;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * A cluster whose nodes each run in a JVM forked from the test JVM.
 *
 * @author José Bolina
 * @since 1.0
 */
final class ForkedClusterDriver implements JGroupsClusterDriver {

    private static final Logger LOG = LogManager.getLogger(ForkedClusterDriver.class);
    private static final Duration FORM_TIMEOUT = Duration.ofSeconds(30);

    static {
        // Last resort for a test that never calls stop.
        // No forked JVM should outlive the test JVM.
        Runnable hook = () ->
                ProcessHandle.current().descendants()
                        .forEach(ProcessHandle::destroyForcibly);
        Runtime.getRuntime().addShutdownHook(new Thread(hook));
    }

    private final JGroupsClusterConfiguration configuration;
    private final List<ForkedNode> nodes = new ArrayList<>();

    ForkedClusterDriver(JGroupsClusterConfiguration configuration) {
        this.configuration = configuration;
        clearLogs(logDirectory());
        for (int i = 0; i < configuration.size(); i++) {
            nodes.add(new ForkedNode(this, i, configuration.version()));
        }
    }

    @Override
    public void start() {
        try {
            LOG.info("Starting {} nodes", nodes.size());
            for (ForkedNode node : nodes) {
                if (!node.isRunning())
                    node.start();
            }
            Util.waitUntil(FORM_TIMEOUT.toMillis(), 100, this::isFormed, () -> "Cluster did not form: " + views());
        } catch (TimeoutException e) {
            stop();
            throw new IllegalStateException(e.getMessage(), e);
        } catch (RuntimeException e) {
            stop();
            throw e;
        }
    }

    @Override
    public void stop() {
        LOG.info("Stopping cluster {}", configuration.name());
        RuntimeException failure = null;
        // Highest index first, so the coordinator leaves last.
        for (int i = nodes.size() - 1; i >= 0; i--) {
            try {
                nodes.get(i).stop();
            } catch (RuntimeException e) {
                if (failure == null)
                    failure = e;
                else
                    failure.addSuppressed(e);
            }
        }

        if (failure != null) {
            LOG.error("Failed stopping cluster: {}", configuration.name(), failure);
            throw failure;
        }
    }

    @Override
    public int size() {
        return nodes.size();
    }

    @Override
    public JGroupsNodeDriver node(int index) {
        return forkedNode(index);
    }

    @Override
    public JGroupsNodeDriver add(JGroupsVersion version) {
        ForkedNode node = new ForkedNode(this, nodes.size(), version);
        nodes.add(node);
        return node;
    }

    /**
     * Returns the description of this cluster.
     *
     * @return the configuration the cluster was built with.
     */
    JGroupsClusterConfiguration configuration() {
        return configuration;
    }

    /**
     * Returns the node with the given index as its implementation.
     *
     * @param index the index of the node.
     * @return the node.
     * @throws IndexOutOfBoundsException if no node has that index.
     */
    ForkedNode forkedNode(int index) {
        return nodes.get(index);
    }

    /**
     * Returns the index of the node with the given logical name.
     * <p>
     * A stopped node keeps the name of its last start, so members of views and senders of messages can still be
     * mapped after the node stopped.
     * </p>
     *
     * @param name the logical name of a member.
     * @return the index of the node with that name.
     * @throws IllegalStateException if no node of this cluster has that name.
     */
    int indexOf(String name) {
        for (ForkedNode node : nodes) {
            if (name.equals(node.lastName()))
                return node.index();
        }
        throw new IllegalStateException(name + " is not a node of cluster " + configuration.name());
    }

    /**
     * Returns the logical name of every node, by index.
     * <p>
     * Operations refer to nodes by index, and the node they run on maps the names to addresses.
     * </p>
     *
     * @return the name of each node's last start; {@code null} for a node that has no name yet.
     */
    String[] names() {
        return nodes.stream().map(ForkedNode::lastName).toArray(String[]::new);
    }

    /**
     * Returns the hosts a starting node contacts to discover the cluster.
     *
     * @return the address and port of every node of the cluster, in the format of TCPPING's {@code initial_hosts}.
     */
    String initialHosts() {
        return IntStream.range(0, nodes.size())
                .mapToObj(i -> "127.0.0.1[" + ForkedNode.bindPort(i) + "]")
                .collect(Collectors.joining(","));
    }

    /**
     * Returns the directory the nodes of this cluster write their logs to.
     *
     * @return the log directory of this cluster.
     */
    Path logDirectory() {
        return Path.of("target", "compatibility", configuration.name());
    }

    /**
     * Returns whether every running node has the same view, made of exactly the running nodes.
     *
     * @return {@code true} if the running nodes form one cluster.
     */
    private boolean isFormed() {
        List<JGroupsView> views = runningNodes().stream().map(ForkedNode::view).toList();
        return !views.isEmpty()
                && views.stream().distinct().count() == 1
                && views.getFirst().members().size() == views.size();
    }

    /**
     * Returns the views of the running nodes, for failure messages.
     *
     * @return one line per running node with its view.
     */
    private String views() {
        return runningNodes().stream()
                .map(node -> node + ": " + node.view())
                .collect(Collectors.joining(System.lineSeparator(), System.lineSeparator(), ""));
    }

    /**
     * Returns the nodes whose JVM is running.
     *
     * @return the running nodes, in index order.
     */
    private List<ForkedNode> runningNodes() {
        return nodes.stream().filter(ForkedNode::isRunning).toList();
    }

    private static void clearLogs(Path directory) {
        if (!Files.isDirectory(directory))
            return;

        try (DirectoryStream<Path> logs = Files.newDirectoryStream(directory, "node-*.log")) {
            for (Path log : logs) {
                Files.delete(log);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot delete the node logs in: " + directory, e);
        }
    }
}
