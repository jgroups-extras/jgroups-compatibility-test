package org.jgroups.compatibility;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;

import org.jgroups.compatibility.internal.JGroupsClusterExtension;
import org.jgroups.compatibility.internal.KnownBreak;
import org.jgroups.compatibility.internal.dataset.Caller;
import org.jgroups.compatibility.operations.ProtocolFeatures;
import org.jgroups.compatibility.operations.ProtocolFeatures.Feature;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Verifies that a newer JGroups version keeps the features of every protocol that users rely on.
 * <p>
 * Users configure protocols by property names in XML, and monitor and manage them through JMX attributes and
 * operations. A feature that a newer version removes or changes breaks the configuration or the tooling of a cluster
 * that upgrades to it. JGroups removes features only in a new major or minor version, never in a patch.
 * </p>
 * <p>
 * The cluster has two nodes. Index 0 runs the version given by {@code -Djgroups.cluster.from}, and index 1 the version
 * given by {@code -Djgroups.cluster.to}. Each node scans the protocols of its own version.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
final class ProtocolFeaturesTest {

    @RegisterExtension
    static final JGroupsClusterExtension CLUSTER = new JGroupsClusterExtension(() ->
            JGroupsClusterBuilder.configuration(JGroupsConfiguration.asDefault(JGroupsConfiguration.DEFAULT_STACK))
                    .version(JGroupsVersion.from())
                    .size(1)
                    .build());

    // The features of an older version that a newer one removes or changes, each with the known break that explains it.
    private static final Map<Feature, KnownBreak> KNOWN_BREAKS;

    static {
        Map<Feature, KnownBreak> breaks = new HashMap<>();
        breaks.put(new Feature("org.jgroups.protocols.TCP", Feature.Kind.OPERATION, "clearConnections()", "org.jgroups.protocols.TCP"), KnownBreak.CLEAR_CONNECTIONS);
        breaks.put(new Feature("org.jgroups.protocols.TCP_NIO2", Feature.Kind.OPERATION, "clearConnections()", "void"), KnownBreak.CLEAR_CONNECTIONS);

        // Every transport can be configured with `PerDestinationBundler`, so each one has the attribute.
        // From 5.5.4 on, the transports inherit the bundler from `TPConfig`, which then reports the attribute.
        List<String> transports = List.of(
                "org.jgroups.protocols.SHARED_LOOPBACK",
                "org.jgroups.protocols.SimpleTCP",
                "org.jgroups.protocols.TCP",
                "org.jgroups.protocols.TCP_NIO2",
                "org.jgroups.protocols.TPConfig",
                "org.jgroups.protocols.TUNNEL",
                "org.jgroups.protocols.UDP",
                "org.jgroups.util.MockTransport");
        for (String transport : transports) {
            Feature f = new Feature(transport, Feature.Kind.ATTRIBUTE, "per_destination_bundler.msgs_available", "java.util.concurrent.atomic.AtomicInteger");
            breaks.put(f, KnownBreak.PER_DESTINATION_BUNDLER_MESSAGES);
        }
        KNOWN_BREAKS = Map.copyOf(breaks);
    }

    /**
     * Adds and starts a node on the newer version, at index 1.
     *
     * @param cluster the cluster started on the older version, with one node.
     */
    @BeforeAll
    static void addNode(JGroupsClusterDriver cluster) {
        cluster.add(JGroupsVersion.to()).start();
    }

    /**
     * Verifies that the scan finds a feature of every kind, on both versions.
     * <p>
     * A scan that misses a kind of feature would let the comparison pass on a version that removes such features. The
     * expected features exist from 5.5.0 on. The password of {@code JDBC_PING} is a property that JMX does not show,
     * so the scan must find properties without JMX.
     * </p>
     *
     * @param scanner the version of the node that scans.
     * @param cluster the cluster with a node on each version.
     * @throws AssertionError if the scan misses one of the expected features.
     */
    @ParameterizedTest
    @EnumSource(Caller.class)
    void testScanFindsEveryKindOfFeature(Caller scanner, JGroupsClusterDriver cluster) {
        JGroupsNodeDriver node = scanner.node(cluster);

        Set<Feature> features = node.execute(ProtocolFeatures.scan());

        List<Feature> expected = List.of(
                new Feature("org.jgroups.protocols.TCP", Feature.Kind.PROPERTY, "bind_port", "int"),
                new Feature("org.jgroups.protocols.JDBC_PING", Feature.Kind.PROPERTY, "connection_password",
                        "java.lang.String"),
                new Feature("org.jgroups.protocols.TCP", Feature.Kind.ATTRIBUTE, "open_connections", "int"),
                new Feature("org.jgroups.protocols.TCP", Feature.Kind.OPERATION, "clearDifferentClusterCache()",
                        "org.jgroups.protocols.TP"));

        // Only the missing features are printed, instead of the thousands the scan finds.
        assertThat(expected)
                .as("expected features missing from the scan of %s", node)
                .filteredOn(feature -> !features.contains(feature))
                .isEmpty();
    }

    /**
     * Verifies that the scan finds the features of every implementation a component can be configured with, on both
     * versions.
     * <p>
     * A protocol creates some components only when it starts, such as the bundler and the diagnostics handler of a
     * transport, and XML picks the implementation of others, such as the token of {@code AUTH} or the message
     * processing policy. A fresh protocol holds no such component, or only its default implementation, so XML
     * properties and JMX attributes of the others exist only once a configured stack starts. Each expected feature
     * belongs to a component that a fresh protocol lacks.
     * </p>
     *
     * @param scanner the version of the node that scans.
     * @param cluster the cluster with a node on each version.
     * @throws AssertionError if the scan misses one of the expected features.
     */
    @ParameterizedTest
    @EnumSource(Caller.class)
    void testScanFindsTheFeaturesOfEveryComponentImplementation(Caller scanner, JGroupsClusterDriver cluster) {
        JGroupsNodeDriver node = scanner.node(cluster);

        Set<Feature> features = node.execute(ProtocolFeatures.scan());

        List<Feature> expected = List.of(
                // The transport creates its bundler when it starts.
                new Feature("org.jgroups.protocols.TCP", Feature.Kind.PROPERTY, "bundler.capacity", "int"),
                new Feature("org.jgroups.protocols.TCP", Feature.Kind.ATTRIBUTE,
                        "transfer_queue_bundler.capacity", "int"),
                // The transport creates its diagnostics handler when it starts.
                new Feature("org.jgroups.protocols.TCP", Feature.Kind.ATTRIBUTE,
                        "diagnostics_handler.enabled", "boolean"),
                // The default policy is another implementation.
                new Feature("org.jgroups.protocols.TCP", Feature.Kind.PROPERTY,
                        "msg_processing_policy.max_size", "int"),
                // The token is set by `auth_class`, and the property of `X509Token` is hidden from JMX.
                new Feature("org.jgroups.protocols.AUTH", Feature.Kind.PROPERTY, "auth_token.keystore_password",
                        "java.lang.String"));

        // Only the missing features are printed, instead of the thousands the scan finds.
        assertThat(expected)
                .as("expected component features missing from the scan of %s", node)
                .filteredOn(feature -> !features.contains(feature))
                .isEmpty();
    }

    /**
     * Verifies that the newer version has every feature of the older one, unless a known break removes or changes it.
     * <p>
     * Only a new major or minor version may remove or change features. Between versions of the same stream, such as
     * 5.5.0 and 5.5.8, the test fails with every feature that is gone. Between streams it lists them and is skipped.
     * </p>
     *
     * @param cluster the cluster with a node on each version.
     * @throws AssertionError if the newer version of the same stream removes or changes a feature without a known
     *                        break.
     */
    @Test
    void testNewerVersionKeepsEveryFeatureOfTheOlder(JGroupsClusterDriver cluster) {
        JGroupsVersion from = JGroupsVersion.from();
        JGroupsVersion to = JGroupsVersion.to();
        Set<Feature> older = cluster.node(0).execute(ProtocolFeatures.scan());
        Set<Feature> newer = cluster.node(1).execute(ProtocolFeatures.scan());

        List<String> breaks = breaks(older, newer, from, to);

        if (!from.isSameStream(to)) {
            assumeThat(breaks)
                    .as("features of %s that %s, of another stream, removes or changes", from, to)
                    .isEmpty();
            return;
        }
        // Each break is a failure of its own, so each one says how to accept it.
        SoftAssertions.assertSoftly(softly -> breaks.forEach(description ->
                softly.fail(description
                        + " If the change is accepted, add the feature to KNOWN_BREAKS with its KnownBreak.")));
    }

    /**
     * Describes every feature of the older version that the newer one lacks, unless a known break explains it.
     * <p>
     * A removed protocol is described once, instead of once for each of its features. A feature whose type changed
     * names its old and new types. Every description names both versions.
     * </p>
     *
     * @param older the features of the older version.
     * @param newer the features of the newer version.
     * @param from  the older version.
     * @param to    the newer version.
     * @return one description per removed protocol, and per removed or changed feature, in order of protocol, kind
     * and name.
     */
    private static List<String> breaks(Set<Feature> older, Set<Feature> newer, JGroupsVersion from, JGroupsVersion to) {
        Set<String> protocols = newer.stream().map(Feature::protocol).collect(Collectors.toSet());
        List<Feature> missing = older.stream()
                .filter(feature -> !newer.contains(feature))
                .filter(feature -> !isKnownBreak(feature))
                .sorted(Comparator.comparing(Feature::protocol)
                        .thenComparing(Feature::kind)
                        .thenComparing(Feature::name))
                .toList();

        List<String> breaks = new ArrayList<>();
        Set<String> removed = new HashSet<>();
        for (Feature feature : missing) {
            if (!protocols.contains(feature.protocol())) {
                if (removed.add(feature.protocol()))
                    breaks.add(String.format("%s removes the protocol %s, which %s has.",
                            to, feature.protocol(), from));
                continue;
            }

            Optional<Feature> changed = newer.stream()
                    .filter(other -> other.protocol().equals(feature.protocol())
                            && other.kind() == feature.kind()
                            && other.name().equals(feature.name()))
                    .findAny();
            String type = feature.kind() == Feature.Kind.OPERATION ? "return type" : "type";
            breaks.add(changed
                    .map(other -> String.format("%s changes the %s of %s from %s, as in %s, to %s.",
                            to, type, describe(feature), feature.type(), from, other.type()))
                    .orElseGet(() -> String.format("%s removes %s, which %s has with %s %s.",
                            to, describe(feature), from, type, feature.type())));
        }
        return breaks;
    }

    /**
     * Names a feature the way a reader of a failure looks for it.
     *
     * @param feature the feature.
     * @return its kind, name and protocol, e.g. {@code the operation clearConnections() of org.jgroups.protocols.TCP}.
     */
    private static String describe(Feature feature) {
        return String.format("the %s %s of %s", feature.kind().name().toLowerCase(Locale.ROOT), feature.name(),
                feature.protocol());
    }

    /**
     * Returns whether a known break that applies to the versions under test explains a feature's removal or change.
     *
     * @param feature the feature of the older version that the newer one lacks.
     * @return {@code true} if the feature has a known break, and it applies to {@code from} and {@code to}.
     */
    private static boolean isKnownBreak(Feature feature) {
        KnownBreak known = KNOWN_BREAKS.get(feature);
        return known != null && known.applies();
    }
}
