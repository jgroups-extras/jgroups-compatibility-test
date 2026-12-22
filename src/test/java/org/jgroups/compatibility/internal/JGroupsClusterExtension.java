package org.jgroups.compatibility.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import org.jgroups.compatibility.JGroupsClusterBuilder;
import org.jgroups.compatibility.JGroupsClusterDriver;
import org.jgroups.compatibility.internal.logging.TestNameLookup;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

import org.awaitility.core.ConditionTimeoutException;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ParameterContext;
import org.junit.jupiter.api.extension.ParameterResolutionException;
import org.junit.jupiter.api.extension.ParameterResolver;

/**
 * Runs one JGroups cluster for the test class that registers it.
 * <p>
 * The cluster starts before the first test of the class and stops after the last one, also when a test or the start
 * failed. Test methods and constructors receive it as a {@link JGroupsClusterDriver} parameter.
 * </p>
 * <p>
 * Register it in a {@code static} field annotated with {@code @RegisterExtension}. One instance serves one test class,
 * and only a static field receives the callbacks around the whole class.
 * </p>
 *
 * @author José Bolina
 */
public final class JGroupsClusterExtension implements BeforeAllCallback, AfterAllCallback, ParameterResolver {

    private final Supplier<JGroupsClusterDriver> factory;

    // Assigned before start(), so afterAll() also stops a cluster that failed to start.
    private JGroupsClusterDriver cluster;

    /**
     * Creates the extension for the cluster the factory describes.
     * <p>
     * The factory is called once, before the first test of the class. A cluster takes its name, and its log
     * directory, from the class that calls {@link JGroupsClusterBuilder#build()}, so the factory must be a lambda
     * written in the test class, not a method reference to another class.
     * </p>
     *
     * @param factory builds the cluster without starting it.
     * @throws NullPointerException if {@code factory} is {@code null}.
     */
    public JGroupsClusterExtension(Supplier<JGroupsClusterDriver> factory) {
        this.factory = Objects.requireNonNull(factory, "factory");
    }

    /**
     * Names the test JVM's log after the test class, then builds and starts the cluster.
     *
     * @param context the context of the test class.
     * @throws IllegalStateException if the cluster cannot be built, or a node does not start or join in time.
     */
    @Override
    public void beforeAll(ExtensionContext context) {
        TestNameLookup.set(context.getRequiredTestClass().getName());
        cluster = factory.get();
        cluster.start();
    }

    /**
     * Stops every node of the cluster, also when a test or the start failed, and fails the test class if a node JVM
     * is still running 15s later.
     * <p>
     * A node JVM still running at the timeout is killed before the failure, so the next test class still finds its
     * ports free and the leak is reported once, against the class that caused it. Does nothing if the cluster was
     * never built.
     * </p>
     *
     * @param context the context of the test class.
     * @throws ConditionTimeoutException if a node JVM is still running after 15 seconds.
     */
    @Override
    public void afterAll(ExtensionContext context) {
        if (cluster == null)
            return;

        cluster.stop();

        try {
            // The test JVM starts no processes other than nodes, so every child still alive here leaked from this class.
            Supplier<List<ProcessHandle>> checker = () ->
                    ProcessHandle.current().children().filter(ProcessHandle::isAlive).toList();
            await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                    assertThat(checker.get())
                            .as("Node JVMs still running after %s stopped cluster", context.getRequiredTestClass().getName())
                            .isEmpty());
        } finally {
            ProcessHandle.current().children().forEach(ProcessHandle::destroyForcibly);
        }
    }

    /**
     * Tells whether the parameter is the cluster.
     *
     * @param parameterContext the parameter to resolve.
     * @param extensionContext the context of the test or of the test class.
     * @return {@code true} if the parameter is declared as {@link JGroupsClusterDriver}.
     */
    @Override
    public boolean supportsParameter(ParameterContext parameterContext, ExtensionContext extensionContext) throws ParameterResolutionException {
        return parameterContext.getParameter().getType() == JGroupsClusterDriver.class;
    }

    /**
     * Returns the cluster started for the test class.
     *
     * @param parameterContext the parameter to resolve.
     * @param extensionContext the context of the test or of the test class.
     * @return the running cluster.
     */
    @Override
    public @Nullable Object resolveParameter(ParameterContext parameterContext, ExtensionContext extensionContext) throws ParameterResolutionException {
        return cluster;
    }
}
