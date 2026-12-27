package org.jgroups.compatibility.internal;

import org.jgroups.compatibility.JGroupsConfiguration;
import org.jgroups.conf.ConfiguratorFactory;
import org.jgroups.conf.ProtocolConfiguration;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.extension.ConditionEvaluationResult;
import org.junit.jupiter.api.extension.ExecutionCondition;
import org.junit.jupiter.api.extension.ExtensionConfigurationException;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.platform.commons.support.AnnotationSupport;

/**
 * Evaluates {@link EnabledIfProtocol} against the protocols of the stack of the run.
 *
 * <p>
 * JUnit evaluates it before any lifecycle callback, once for the class and once for each method. It only reads the
 * stack file, so a disabled class never starts a node.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
final class ProtocolCondition implements ExecutionCondition {

    /**
     * Enables the element if it has no {@link EnabledIfProtocol}, or if the stack holds every protocol it names.
     *
     * @param context the class or method being evaluated.
     * @return the result, naming the stack and the missing protocols when disabled.
     * @throws ExtensionConfigurationException if the stack file cannot be read.
     */
    @Override
    public ConditionEvaluationResult evaluateExecutionCondition(ExtensionContext context) {
        Optional<EnabledIfProtocol> optional = AnnotationSupport.findAnnotation(context.getElement(), EnabledIfProtocol.class);
        if (optional.isEmpty())
            return ConditionEvaluationResult.enabled("No @EnabledIfProtocol");

        EnabledIfProtocol annotation = optional.get();
        // The same choice the test's cluster makes, without building it.
        String stack = JGroupsConfiguration.asDefault(annotation.stack()).stack();
        Set<Class<?>> present = protocols(stack);
        List<String> missing = Arrays.stream(annotation.value())
                .filter(protocol -> !present.contains(protocol))
                .map(Class::getSimpleName)
                .toList();

        return missing.isEmpty()
                ? ConditionEvaluationResult.enabled(String.format("%s holds %s", stack, Arrays.toString(annotation.value())))
                : ConditionEvaluationResult.disabled(String.format("%s has no %s", stack, missing));
    }

    /**
     * Returns the classes of the protocols a stack file holds.
     *
     * @param stack the stack file, as a classpath resource.
     * @return the protocol classes, resolved by the test JVM's JGroups.
     * @throws ExtensionConfigurationException if the stack file cannot be read or names an unknown protocol.
     */
    private static Set<Class<?>> protocols(String stack) {
        try {
            Set<Class<?>> classes = new HashSet<>();

            // JGroups parses its own stack format.
            for (ProtocolConfiguration configuration : ConfiguratorFactory.getStackConfigurator(stack).getProtocolStack()) {
                classes.add(configuration.loadProtocolClass(ProtocolCondition.class));
            }
            return classes;
        } catch (Exception e) {
            throw new ExtensionConfigurationException("Cannot read the protocols of stack: " + stack, e);
        }
    }
}
