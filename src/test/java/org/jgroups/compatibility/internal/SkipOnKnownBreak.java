package org.jgroups.compatibility.internal;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.junit.jupiter.api.extension.ExtendWith;

/**
 * Skips a test class or method when one of the given known breaks applies to the versions under test.
 * <p>
 * A test that fails only because of a documented, accepted difference between versions is skipped instead of
 * failing, and the skip message names the break, its issue and its reason. The test runs on every other pair.
 * </p>
 * <p>
 * The condition only reads the version properties, so a skipped class starts no node.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@ExtendWith(KnownBreakCondition.class)
public @interface SkipOnKnownBreak {

    /**
     * Returns the breaks that make the test fail.
     *
     * @return the breaks, any one of which skips the test when it applies.
     */
    KnownBreak[] value();
}
