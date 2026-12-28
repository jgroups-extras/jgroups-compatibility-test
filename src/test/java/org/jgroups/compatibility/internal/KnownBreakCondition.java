package org.jgroups.compatibility.internal;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.extension.ConditionEvaluationResult;
import org.junit.jupiter.api.extension.ExecutionCondition;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.platform.commons.support.AnnotationSupport;

/**
 * Evaluates {@link SkipOnKnownBreak} against the versions under test.
 * <p>
 * JUnit evaluates it before any lifecycle callback, once for the class and once for each method, so a skipped class
 * never starts a node.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
public class KnownBreakCondition implements ExecutionCondition {

    /**
     * Disables the element if one of the breaks it names applies to the versions under test.
     *
     * @param context the class or method being evaluated.
     * @return the result, naming every applying break when disabled.
     * @throws IllegalStateException if a version property is not set or names a version that cannot be found.
     */
    @Override
    public ConditionEvaluationResult evaluateExecutionCondition(ExtensionContext context) {
        Optional<SkipOnKnownBreak> optional = AnnotationSupport.findAnnotation(context.getElement(), SkipOnKnownBreak.class);
        if (optional.isEmpty())
            return ConditionEvaluationResult.enabled("No @SkipOnKnownBreak");

        SkipOnKnownBreak annotation = optional.get();
        List<KnownBreak> applying = Arrays.stream(annotation.value())
                .filter(KnownBreak::applies)
                .toList();

        return applying.isEmpty()
                ? ConditionEvaluationResult.enabled("No known break applies to the versions under test")
                : ConditionEvaluationResult.disabled("Known break: " + applying);
    }
}
