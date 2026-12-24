package org.jgroups.compatibility;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.LockSupport;

import javax.management.JMX;
import javax.management.ObjectName;
import javax.management.remote.JMXConnector;
import javax.management.remote.JMXConnectorFactory;
import javax.management.remote.JMXServiceURL;

/**
 * A node running in a JVM forked from the test JVM, controlled over JMX through its {@link NodeAgent}.
 *
 * @author José Bolina
 * @since 1.0
 */
final class ForkedNode implements JGroupsNodeDriver {

    // Each test JVM gets its own block of ports, so test classes in parallel JVMs never share one.
    // FD_SOCK2 binds 100 above the TCP port, so a block holds at most this many nodes.
    private static final int PORTS_PER_BLOCK = 10;
    private static final int PORT_OFFSET = PORTS_PER_BLOCK * Integer.getInteger("jgroups.compatibility.portBlock", 0);
    private static final int BIND_PORT_BASE = 17800 + PORT_OFFSET;
    private static final int JMX_PORT_BASE = 19100 + PORT_OFFSET;
    private static final Duration START_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration STOP_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration SIGNAL_TIMEOUT = Duration.ofSeconds(5);

    // The JMX agent's default filter (conf/management/management.properties) plus JGroups' classes.
    // This allows operations and protocol classes be serialised automatically with the Serializable interface.
    // We don't need to implement serialisation to submit operations in JMX.
    private static final String SERIALIZATION_FILTER = String.join(";",
            "java.lang.*", "java.lang.reflect.Proxy", "java.math.BigInteger", "java.math.BigDecimal", "java.util.*",
            "javax.management.*", "javax.management.modelmbean.*", "javax.management.monitor.*",
            "javax.management.openmbean.*", "javax.management.relation.*", "javax.management.remote.*",
            "javax.management.remote.rmi.*", "javax.management.timer.*", "javax.rmi.ssl.*", "java.rmi.MarshalledObject",
            "java.rmi.dgc.*", "java.rmi.server.*", "javax.security.auth.Subject", "org.jgroups.**", "!*");

    private final ForkedClusterDriver cluster;
    private final int index;
    private final JGroupsVersion version;

    // Fields can be read from different threads.
    private volatile Process process;
    private volatile JMXConnector connector;
    private volatile NodeAgent.Control control;

    // Set between pause and the next resume, stop, or kill.
    private volatile boolean paused;

    // Name of the last start.
    // Kept after stop so other nodes can still map it to this index.
    private volatile String name;

    /**
     * Creates a node that is not started.
     *
     * @param cluster the cluster the node belongs to.
     * @param index the index of the node in the cluster.
     * @param version the JGroups version the node runs.
     * @throws IllegalArgumentException if the index does not fit in this test JVM's block of ports.
     */
    ForkedNode(ForkedClusterDriver cluster, int index, JGroupsVersion version) {
        // A node beyond the block would take the ports of the next test JVM's nodes.
        if (index >= PORTS_PER_BLOCK)
            throw new IllegalArgumentException(String.format("node-%d does not fit in a block of %d ports", index, PORTS_PER_BLOCK));
        this.cluster = cluster;
        this.index = index;
        this.version = version;
    }

    /**
     * Returns the TCP port the node with the given index binds to.
     *
     * @param index the index of a node.
     * @return the node's TCP port.
     */
    static int bindPort(int index) {
        return BIND_PORT_BASE + index;
    }

    @Override
    public int index() {
        return index;
    }

    @Override
    public String name() {
        requireRunning();
        return lastName();
    }

    /**
     * Returns the logical name of this node's last start.
     *
     * @return the last logical name, also after the node stopped; {@code null} if it never started.
     */
    String lastName() {
        NodeAgent.Control running = control;
        if (name == null && running != null)
            name = running.name();
        return name;
    }

    @Override
    public JGroupsVersion version() {
        return version;
    }

    @Override
    public boolean isRunning() {
        return process != null && process.isAlive();
    }

    @Override
    public void start() {
        if (isRunning())
            throw new IllegalStateException(this + " is already running");

        Path log = cluster.logDirectory().resolve("node-" + index + ".log");
        try {
            process = fork(log);
            connector = connect();
            control = JMX.newMBeanProxy(connector.getMBeanServerConnection(), new ObjectName(NodeAgent.OBJECT_NAME), NodeAgent.Control.class);
            control.connect(cluster.configuration().name());
            name = control.name();
        } catch (Exception e) {
            kill();
            throw new IllegalStateException(String.format("%s failed to start, see %s", this, log.toAbsolutePath()), e);
        }
    }

    @Override
    public void stop() {
        if (process == null)
            return;

        try {
            if (process.isAlive()) {
                // A paused JVM never answers, so closing it would block forever.
                if (paused)
                    resume();

                control.close();
            }
        } catch (RuntimeException ignore) {
            // The JVM can exit before the call returns.
            // Waiting for the process below decides whether it stopped.
        }

        awaitExit();
    }

    @Override
    public void kill() {
        if (process == null)
            return;

        // SIGKILL on Unix.
        // The node gets no chance to leave the cluster gracefully.
        process.destroyForcibly();
        awaitExit();
    }

    @Override
    public void pause() {
        requireRunning();
        // SIGSTOP freezes every thread, but the kernel keeps the sockets open.
        signal("STOP");
        paused = true;
    }

    @Override
    public void resume() {
        requireRunning();
        signal("CONT");
        paused = false;
    }

    @Override
    public JGroupsView view() {
        String[] view = requireRunning().view();
        if (view.length == 0)
            throw new IllegalStateException(this + " has no view");

        List<JGroupsView.Member> members = new ArrayList<>();
        for (int i = 1; i < view.length; i++) {
            members.add(new JGroupsView.Member(cluster.indexOf(view[i]), view[i]));
        }
        return new JGroupsView(Integer.parseInt(view[0]), members.getFirst(), members);
    }

    @Override
    public void multicast(int payloadSize) {
        NodeAgent.Control running = requireRunning();
        try {
            running.multicast(payloadSize);
        } catch (Exception e) {
            throw new IllegalStateException(this + " failed to multicast", e);
        }
    }

    @Override
    public void send(int index, int payloadSize) {
        NodeAgent.Control running = requireRunning();
        String target = cluster.forkedNode(index).name();
        try {
            running.send(target, payloadSize);
        } catch (Exception e) {
            throw new IllegalStateException(String.format("%s failed to send to %s", this, target), e);
        }
    }

    @Override
    public long received(int index) {
        NodeAgent.Control running = requireRunning();
        String sender = cluster.forkedNode(index).lastName();
        return sender == null ? 0 : running.received(sender);
    }

    @Override
    public <T> T execute(JGroupsOperation<T> operation) {
        NodeAgent.Control running = requireRunning();
        try {
            return running.execute(operation, cluster.names());
        } catch (Exception e) {
            throw new IllegalStateException(String.format("%s failed to execute %s", this, operation), e);
        }
    }

    @Override
    public <T> T query(JGroupsQuery<T> query) {
        requireRunning();
        JMXConnector running = connector;
        try {
            return query.apply(running.getMBeanServerConnection(), cluster.configuration().name());
        } catch (Exception e) {
            throw new IllegalStateException(String.format("%s failed to query %s", this, query), e);
        }
    }

    @Override
    public String toString() {
        return String.format("node-%d (%s%s)", index, version, isRunning() ? ", " + name : "");
    }

    private Process fork(Path log) throws IOException {
        Files.createDirectories(log.getParent());
        int jmxPort = JMX_PORT_BASE + index;

        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.add("-cp");
        // Agent classes and stack files first, then exactly one version of JGroups.
        // Include log4j2 classes to have some logging configuration when needed.
        command.add(String.join(File.pathSeparator,
                codeSource(NodeAgent.class).toString(),
                codeSource(org.apache.logging.log4j.LogManager.class).toString(),
                codeSource(org.apache.logging.log4j.core.Logger.class).toString(),
                version.classpath().toString()));
        command.add("-Djava.net.preferIPv4Stack=true");
        // JGroups drops messages from another minor version unless the version check is off.
        command.add("-Djgroups.version.check=false");
        command.add("-Djgroups.cluster.bind_port=" + bindPort(index));
        command.add("-Djgroups.cluster.initial_hosts=" + cluster.initialHosts());
        command.add("-Djgroups.compatibility.node=true");

        // Insert and load logging configuration.
        addPropertyIfSet(command, "log4j.configurationFile");
        addPropertyIfSet(command, "jgroups.log.level");

        // JMX on loopback without authentication.
        // The test JVM is the only client.
        command.add("-Dcom.sun.management.jmxremote.port=" + jmxPort);
        command.add("-Dcom.sun.management.jmxremote.rmi.port=" + jmxPort);
        command.add("-Dcom.sun.management.jmxremote.host=127.0.0.1");
        command.add("-Djava.rmi.server.hostname=127.0.0.1");
        command.add("-Dcom.sun.management.jmxremote.authenticate=false");
        command.add("-Dcom.sun.management.jmxremote.ssl=false");
        command.add("-Dcom.sun.management.jmxremote.serial.filter.pattern=" + SERIALIZATION_FILTER);

        // Added last, so a test's own properties win over the above ones.
        cluster.configuration().properties().forEach((k, v) -> command.add("-D" + k + "=" + v));
        command.add(NodeAgent.class.getName());
        command.add(cluster.configuration().stack());

        return new ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()))
                .start();
    }

    private void signal(String signal) {
        // The JDK can only send SIGTERM and SIGKILL, other signals needs to be sent with kill(1).
        String command = String.format("kill -%s %d", signal, process.pid());
        try {
            Process kill = new ProcessBuilder("kill", "-" +  signal, Long.toString(process.pid()))
                    .redirectErrorStream(true)
                    .start();
            if (!kill.waitFor(SIGNAL_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
                kill.destroyForcibly();
                throw new IllegalStateException(String.format("%s: '%s' did not finish within %s", this, command, SIGNAL_TIMEOUT));
            }

            if (kill.exitValue() != 0)
                throw new IllegalStateException(String.format("%s: '%s' exited with code %d", this, command, kill.exitValue()));
        } catch (IOException e) {
            throw new IllegalStateException(String.format("%s: '%s' failed", this, command), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(String.format("%s: interrupted while running '%s'", this, command), e);
        }
    }

    /**
     * Passes a system property of the test JVM on to the node, when it is set.
     * <p>
     * The node runs in its own JVM, so the logging configuration and the properties it reads must be given to it
     * explicitly.
     * </p>
     *
     * @param command the command that forks the node.
     * @param property the system property to pass on.
     */
    private static void addPropertyIfSet(List<String> command, String property) {
        String value = System.getProperty(property);
        if (value != null && !value.isBlank())
            command.add("-D" + property + "=" + value);
    }

    /**
     * Returns the classpath entry a class was loaded from in this JVM.
     * <p>
     * Nodes get the agent and log4j2 from the same entries as the test, so their classpath needs no paths of its own.
     * </p>
     *
     * @param type a class loaded by this JVM.
     * @return the jar or classes directory holding the class, e.g. {@code target/classes} for the agent.
     * @throws IllegalStateException if the location of the class cannot be turned into a path.
     */
    private static Path codeSource(Class<?> type) {
        try {
            return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException("Cannot locate the classes of: " + type, e);
        }
    }

    /**
     * Connects to the node's JMX server once the agent has registered its MBean.
     *
     * @return the open connection.
     * @throws IllegalStateException if the node's JVM exits before the agent is reachable.
     * @throws TimeoutException if the agent is not reachable over JMX in time.
     * @throws Exception if the JMX connection fails or the wait is interrupted.
     */
    private JMXConnector connect() throws Exception {
        JMXServiceURL url = new JMXServiceURL("service:jmx:rmi:///jndi/rmi://127.0.0.1:" + (JMX_PORT_BASE + index) + "/jmxrmi");
        ObjectName agent = new ObjectName(NodeAgent.OBJECT_NAME);
        long deadline = System.nanoTime() + START_TIMEOUT.toNanos();
        while (true) {
            if (!process.isAlive())
                throw new IllegalStateException("JVM exited with code: " + process.exitValue());

            try {
                JMXConnector candidate = JMXConnectorFactory.connect(url);
                // The JMX server accepts connections before the agent has registered its MBean.
                if (candidate.getMBeanServerConnection().isRegistered(agent))
                    return candidate;

                candidate.close();
            } catch (IOException ignore) {
                // JMX server not listening yet.
            }

            if (System.nanoTime() > deadline)
                throw new TimeoutException("Agent not reachable over JMX within " + START_TIMEOUT);

            // Just to backoff a little.
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(100));
        }
    }

    /**
     * Waits for the JVM to exit, kills it if it does not exit in time, and releases the JMX connection.
     */
    private void awaitExit() {
        try {
            if (!process.waitFor(STOP_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                process.waitFor();
            }
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
        } finally {
            try {
                if (connector != null)
                    connector.close();
            } catch (IOException ignore) {
                // The JVM on the other side is gone.
            }
            process = null;
            connector = null;
            control = null;
            paused = false;
        }
    }

    /**
     * Returns the agent's control if the node is running.
     *
     * @return the control of the running agent.
     * @throws IllegalStateException if the node is not running.
     */
    private NodeAgent.Control requireRunning() {
        NodeAgent.Control running = control;
        if (!isRunning() || running == null)
            throw new IllegalStateException(this + " is not running");
        return running;
    }
}
