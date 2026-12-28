package org.jgroups.compatibility.samples;

import java.util.concurrent.atomic.AtomicLong;

/**
 * A server object for {@code RpcDispatcher} that keeps a running total.
 *
 * <p>
 * Each node holds its own instance. A call that adds to the total returns the new total, so the caller sees which
 * members ran it, and the total shows how many calls a member ran. Arguments and results are JDK types, which every
 * JGroups version marshals the same way.
 * </p>
 *
 * <p>
 * Every method is safe to call from several threads at once.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
public final class RpcCounterServer {

    private final AtomicLong total = new AtomicLong();

    /**
     * Adds to the total.
     *
     * @param delta the amount to add.
     * @return the total after adding, which includes every addition that completed before.
     */
    public long add(long delta) {
        return total.addAndGet(delta);
    }

    /**
     * Returns the total, leaving it unchanged.
     *
     * @return the sum of every amount added so far.
     */
    public long total() {
        return total.get();
    }

    /**
     * Throws an exception, leaving the total unchanged.
     * <p>
     * The exception is a JDK type, so a caller on any JGroups version can read the type and message of the reply.
     * </p>
     *
     * @param message the message of the exception.
     * @throws IllegalArgumentException always, with the given message.
     */
    public void fail(String message) {
        throw new IllegalArgumentException(message);
    }
}
