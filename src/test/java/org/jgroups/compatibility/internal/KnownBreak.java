package org.jgroups.compatibility.internal;

import org.jgroups.compatibility.JGroupsVersion;

/**
 * The known breaks between JGroups versions, each one an accepted difference that a check must not report.
 * <p>
 * A break is a change made in one release, so it applies to every run whose {@code from} version is older than that
 * release and whose {@code to} version is not. A test that the break makes fail is annotated
 * {@link SkipOnKnownBreak}. Any other check that must accept the difference asks {@link #applies()} where it
 * compares.
 * </p>
 * <p>
 * Every break names its reason and its issue, so a skip or an accepted difference always says why.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
public enum KnownBreak {
    CLEAR_CONNECTIONS("5.5.3",
            """
          The JMX operation `clearConnections()` of `TCP` and `TCP_NIO2` is replaced by `clearConnections(boolean), which JMX does not show.
          """, "https://issues.redhat.com/browse/JGRP-2974"),

    PER_DESTINATION_BUNDLER_MESSAGES("5.5.6",
    """
           The JMX attribute `msgs_available` of `PerDestinationBundler`, an `AtomicInteger` is renamed to `messages_available` and becomes an int.
           """, "https://redhat.atlassian.net/browse/JGRP-3008"),
    ;

    private final String since;
    private final String reason;
    private final String issue;

    /**
     * Creates a known break.
     *
     * @param since  the release that made the change, e.g. {@code 5.5.3}.
     * @param reason what differs between the versions, for a reader of a skip message.
     * @param issue  the issue that tracks the break, such as {@code https://issues.redhat.com/browse/JGRP-2974}.
     */
    KnownBreak(String since, String reason, String issue) {
        this.since = since;
        this.reason = reason;
        this.issue = issue;
    }

    /**
     * Returns whether this break applies to the versions under test.
     * <p>
     * A snapshot or a jar counts as its release, so a {@code to} of {@code 5.5.3.Final-SNAPSHOT} has the change.
     * </p>
     *
     * @return {@code true} if {@code -Djgroups.cluster.from} is older than the release that made the change, and
     * {@code -Djgroups.cluster.to} is not.
     * @throws IllegalStateException    if a version property is not set or names a version that cannot be found.
     * @throws IllegalArgumentException if a version under test, or the release of this break, has no
     *                                  major.minor.patch.
     */
    public boolean applies() {
        return JGroupsVersion.from().isOlderThan(since) && !JGroupsVersion.to().isOlderThan(since);
    }

    /**
     * Returns the break with its release, issue and reason, for skip messages.
     *
     * @return a description of the break.
     */
    @Override
    public String toString() {
        return String.format("%s, since %s, %s. %s", name(), since, issue, reason);
    }
}
