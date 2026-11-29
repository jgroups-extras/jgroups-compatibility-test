package org.jgroups.compatibility.internal;

import org.jgroups.compatibility.JGroupsVersion;

import org.testng.SkipException;

/**
 * Helpers shared by the compatibility tests.
 *
 * @author José Bolina
 * @since 1.0
 */
public final class TestUtil {

    private TestUtil() { }

    /**
     * Skips the running test when a version is older than a release.
     * <p>
     * For a test that checks something a release before {@code release} gets wrong whatever version it is paired
     * with: a defect of that release, not an incompatibility between versions.
     * </p>
     *
     * @param version the version under test, e.g. {@link JGroupsVersion#from()}.
     * @param release the first release the test applies to, e.g. {@code 5.5.7}.
     * @param reason  why older versions are skipped, e.g. the JIRA of the defect.
     * @throws SkipException if {@code version} is older than {@code release}.
     */
    public static void skipIfOlderThan(JGroupsVersion version, String release, String reason) {
       if (version.isOlderThan(release))
           throw new SkipException(String.format("%s is older than %s: %s", version, release, reason));
    }
}
