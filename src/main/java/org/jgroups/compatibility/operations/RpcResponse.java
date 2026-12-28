package org.jgroups.compatibility.operations;

import java.io.Serializable;
import java.util.Objects;

/**
 * The response of one member to an RPC.
 *
 * <p>
 * A response is a {@link Success} with the value the method returned, or a {@link Failure} with the exception it
 * threw. Only the harness creates responses.
 * </p>
 *
 * @param <T> the type of the value the method returns.
 * @author José Bolina
 * @since 1.0
 */
public abstract sealed class RpcResponse<T> implements Serializable {

    /**
     * Returns the response of a method that returned.
     *
     * @param value the value returned, {@code null} for a method without a result.
     * @param <T>   the type of the value.
     * @return the response.
     */
    static <T> RpcResponse<T> success(T value) {
        return new Success<>(value);
    }

    /**
     * Returns the response of a method that threw.
     *
     * @param exception the exception the caller received.
     * @param <T>       the type of the value the method would have returned.
     * @return the response, holding the exception's class name and message.
     */
    static <T> RpcResponse<T> failure(Throwable exception) {
        return new Failure<>(exception.getClass().getName(), exception.getMessage());
    }

    /**
     * A method that returned a value.
     *
     * @param <T> the type of the value.
     */
    public static final class Success<T> extends RpcResponse<T> {
        private final T value;

        private Success(T value) {
            this.value = value;
        }

        /**
         * Returns the value the method returned.
         *
         * @return the value, {@code null} for a method without a result.
         */
        public T value() {
            return value;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Success<?> other
                    && Objects.equals(value, other.value);
        }

        @Override
        public int hashCode() {
            return Objects.hashCode(value);
        }

        @Override
        public String toString() {
            return "Success[" + value + "]";
        }
    }

    public static final class Failure<T> extends RpcResponse<T> {
        private final String type;
        private final String message;

        private Failure(String type, String message) {
            this.type = type;
            this.message = message;
        }

        /**
         * Returns the class name of the exception.
         *
         * @return the fully qualified class name.
         */
        public String type() {
            return type;
        }

        /**
         * Returns the message of the exception.
         *
         * @return the message, {@code null} if the exception had none.
         */
        public String message() {
            return message;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Failure<?> other
                    && type.equals(other.type)
                    && Objects.equals(message, other.message);
        }

        @Override
        public int hashCode() {
            return Objects.hash(type, message);
        }

        @Override
        public String toString() {
            return "Failure[" + type + ": " + message + "]";
        }
    }
}
