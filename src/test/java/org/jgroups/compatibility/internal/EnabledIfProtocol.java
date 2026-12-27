package org.jgroups.compatibility.internal;

import org.jgroups.compatibility.JGroupsConfiguration;
import org.jgroups.stack.Protocol;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.junit.jupiter.api.extension.ExtendWith;

/**
 * Runs a test class or method only if the stack of the run holds every given protocol.
 *
 * <p>
 * Some behaviour exists only in some stacks, such as the credits of {@code MFC} and {@code UFC} in
 * {@code stacks/tcp.xml}. A test of that behaviour is skipped on a stack without those protocols, instead of failing.
 * </p>
 *
 * <p>
 * The stack is the one named by {@value JGroupsConfiguration#STACK_PROPERTY}, or
 * {@value JGroupsConfiguration#DEFAULT_STACK} when the property is not set. The condition reads the stack file and
 * starts nothing. It applies only to a test whose cluster runs on
 * {@code JGroupsConfiguration.asDefault(JGroupsConfiguration.DEFAULT_STACK)}.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@ExtendWith(ProtocolCondition.class)
public @interface EnabledIfProtocol {

    /**
     * Returns the protocols the stack must hold, all of them.
     *
     * @return the protocol classes, for example {@code MFC.class} and {@code UFC.class}.
     */
    Class<? extends Protocol>[] value();

    /**
     * Returns which stack the test uses. Defaults to {@link JGroupsConfiguration#DEFAULT_STACK}.
     *
     * @return Which stack the test uses.
     */
    String stack() default JGroupsConfiguration.DEFAULT_STACK;
}
