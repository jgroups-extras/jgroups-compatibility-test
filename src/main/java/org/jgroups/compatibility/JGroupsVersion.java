package org.jgroups.compatibility;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A JGroups version a node of a compatibility test runs.
 * <p>
 * A version is either the current build under test or a released version resolved from the local Maven repository.
 * Each node runs in its own JVM with only its version of JGroups on the classpath, so nodes of different versions
 * never share classes.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
public final class JGroupsVersion {

    public static final String FROM_PROPERTY = "jgroups.cluster.from";
    public static final String TO_PROPERTY = "jgroups.cluster.to";

    // The major.minor.patch of a version.
    // All of a version without a qualifier, e.g. 5.5.8, which releases publish as 5.5.8.Final, and part of any other name,
    // e.g. 5.5.8.Final or jgroups-5.5.9.Final-SNAPSHOT.jar
    private static final Pattern NUMBERS = Pattern.compile("(\\d+)\\.(\\d+)\\.(\\d+)");

    private final String name;
    private final Path classpath;

    private JGroupsVersion(String name, Path classpath) {
        this.name = name;
        this.classpath = classpath;
    }

    /**
     * Returns the version given by the {@value #FROM_PROPERTY} system property.
     * <p>
     * This is the older version of the pair under test, the one a rolling upgrade starts from. Tests read it instead
     * of naming a version, so the same test runs against any version chosen on the command line.
     * </p>
     *
     * @return the version named by {@value #FROM_PROPERTY}.
     * @throws IllegalStateException if the property is not set, or names a version that cannot be found.
     */
    public static JGroupsVersion from() {
        return fromProperty(FROM_PROPERTY);
    }

    /**
     * Returns the version given by the {@value #TO_PROPERTY} system property.
     * <p>
     * This is the newer version of the pair under test, the one a rolling upgrade moves to. Naming both versions checks
     * any pair, e.g. {@code -Djgroups.cluster.from=5.5.1 -Djgroups.cluster.to=5.5.2}, without changing a test.
     * </p>
     *
     * @return the version named by {@value #TO_PROPERTY}.
     * @throws IllegalStateException if the property is not set, or names a version that cannot be found.
     */
    public static JGroupsVersion to() {
        return fromProperty(TO_PROPERTY);
    }

    /**
     * Returns whether this version is older than a release, by major, minor and micro.
     * <p>
     * A snapshot counts as its release: {@code 5.5.7.Final-SNAPSHOT} is not older than {@code 5.5.7}.
     * </p>
     *
     * @param release the release to compare with, e.g. {@code 5.5.7}.
     * @return {@code true} if this version comes before the release.
     * @throws IllegalArgumentException if either has no major.minor.micro.
     */
    public boolean isOlderThan(String release) {
        return Arrays.compare(numbers(name), numbers(release)) < 0;
    }

    /**
     * Returns whether this version and another are of the same stream, the same major and minor.
     * <p>
     * Versions of one stream, such as 5.5.0 and 5.5.8, must keep every feature, and only a new stream may remove one.
     * A snapshot or a jar counts as its release, so {@code 5.5.9.Final-SNAPSHOT} is of the 5.5 stream.
     * </p>
     *
     * @param other the version to compare with.
     * @return {@code true} if both versions have the same major and minor.
     * @throws IllegalArgumentException if either has no major.minor.micro.
     */
    public boolean isSameStream(JGroupsVersion other) {
        // The micro is left out of the comparison.
        return Arrays.equals(numbers(name), 0, 2, numbers(other.name), 0, 2);
    }

    /**
     * Returns the major, minor and micro of a version, to compare versions in order.
     *
     * @param version a version or the name of one, e.g. {@code 5.5.7}, {@code 5.5.8.Final} or
     *                {@code jgroups-5.5.9.Final-SNAPSHOT.jar}.
     * @return the major, minor and micro, in that order.
     * @throws IllegalArgumentException if the version has no major.minor.micro.
     */
    private static int[] numbers(String version) {
        Matcher matcher = NUMBERS.matcher(version);
        if (!matcher.find())
            throw new IllegalArgumentException("No major.minor.patch in JGroups version: " + version);

        return new int[] {
                Integer.parseInt(matcher.group(1)),
                Integer.parseInt(matcher.group(2)),
                Integer.parseInt(matcher.group(3)),
        };
    }

    /**
     * Returns the version a system property names.
     * <p>
     * A value ending in {@code .jar} is the path of a JGroups jar. Any other value is a release or snapshot in the local
     * Maven repository.
     * </p>
     *
     * @param property the system property naming the version.
     * @return the version the property names.
     * @throws IllegalStateException if the property is not set, the jar does not exist, or the version is not in the
     *                               local Maven repository.
     */
    private static JGroupsVersion fromProperty(String property) {
        String spec = System.getProperty(property);
        if (spec == null || spec.isBlank())
            throw new IllegalStateException(String.format("Set -D%s=<version> to choose the version to test", property));

        return spec.endsWith(".jar")
                ? jar(Path.of(spec))
                : release(spec);
    }

    /**
     * Returns a released version from the local Maven repository.
     * <p>
     * A version without a qualifier, such as {@code 5.5.8}, means the {@code .Final} release. The release is never
     * downloaded: it must already be in the local repository ({@code -Dmaven.repo.local}, or {@code ~/.m2/repository}
     * when unset).
     * </p>
     *
     * @param version the release, e.g. {@code 5.5.8} or {@code 5.5.8.Final}.
     * @return the release.
     * @throws IllegalStateException if the release is not in the local Maven repository.
     */
    private static JGroupsVersion release(String version) {
        String fullVersion = NUMBERS.matcher(version).matches()
                ? version + ".Final"
                : version;
        Path jar = localRepository().resolve(Path.of("org", "jgroups", "jgroups", fullVersion, "jgroups-" + fullVersion + ".jar"));
        if (!Files.isRegularFile(jar))
            throw new IllegalStateException(String.format("JGroups %s is not in the local Maven repository (%s). Fetch it with:%n" +
                            "  mvn dependency:get -Dartifact=org.jgroups:jgroups:%s",
                    fullVersion, jar, fullVersion));
        return new JGroupsVersion(fullVersion, jar);
    }

    /**
     * Returns the version held by a JGroups jar, such as a build of a branch.
     * <p>
     * The version is named after the jar's file name. A relative path is resolved against the working directory of the
     * test JVM, which is the project directory under Maven, so a jar outside the project needs an absolute path.
     * </p>
     *
     * @param jar the path of the JGroups jar.
     * @return the version in the jar.
     * @throws IllegalStateException if there is no file at the path.
     */
    private static JGroupsVersion jar(Path jar) {
        if (!Files.isRegularFile(jar))
            throw new IllegalStateException("No JGroups jar at: " + jar.toAbsolutePath());

        return new JGroupsVersion(jar.getFileName().toString(), jar.toAbsolutePath());
    }

    /**
     * Returns the local Maven repository releases are resolved from.
     *
     * @return the path of the local repository.
     */
    private static Path localRepository() {
        String configured = System.getProperty("maven.repo.local");
        return configured != null && !configured.isBlank()
                ? Path.of(configured)
                : Path.of(System.getProperty("user.home"), ".m2", "repository");
    }

    /**
     * Returns the name of this version, as shown in node names, views and failure messages.
     *
     * @return the version name, e.g. {@code 5.5.8.Final} or {@code current (5.6.0.Final-SNAPSHOT)}.
     */
    public String name() {
        return name;
    }

    /**
     * Returns the classpath entry holding this version of JGroups.
     * <p>
     * Only the forked node needs it, to build the classpath of the node's JVM.
     * </p>
     *
     * @return a jar or a classes directory.
     */
    Path classpath() {
        return classpath;
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof JGroupsVersion other
                && Objects.equals(classpath, other.classpath);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(classpath);
    }

    @Override
    public String toString() {
        return name;
    }
}
