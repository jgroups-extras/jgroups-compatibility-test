package org.jgroups.compatibility;

import org.jgroups.Message;

import java.nio.ByteBuffer;

/**
 * The payload of the messages the harness sends, and the check that a received one is unchanged.
 *
 * <p>
 * Every message sent through {@link JGroupsNodeDriver#multicast(int)} or {@link JGroupsNodeDriver#send(int, int)}
 * carries this payload. Nodes count a received message only if its payload is intact, and operations use the same
 * check to tell the harness's messages from the messages of the stack's own protocols.
 * </p>
 *
 * <p>
 * It runs inside nodes, so it only uses JGroups API present in 5.5.0.
 * </p>
 *
 * @author José Bolina
 * @since 1.0
 */
public final class HarnessPayload {

    // The first bytes of a payload holds its sequence number, the rest follows the pattern.
    private static final int SEQUENCE_BYTES = Long.BYTES;

    private HarnessPayload() { }

    /**
     * Creates a payload of the given size, numbered within the stream of messages it is sent on.
     *
     * @param sequence the number of the message within its stream, starting at 0.
     * @param size     the payload size in bytes.
     * @return the payload.
     * @throws IllegalArgumentException if {@code size} is too small to hold the sequence number.
     */
    static byte[] create(long sequence, int size) {
        if (size < SEQUENCE_BYTES)
            throw new IllegalArgumentException(String.format("A payload needs at least %d bytes, was %d", SEQUENCE_BYTES, size));

        byte[] payload = new byte[size];
        ByteBuffer.wrap(payload).putLong(sequence);
        for (int i = SEQUENCE_BYTES; i < size; i++) {
            payload[i] = patternAt(i);
        }
        return payload;
    }

    /**
     * Returns the sequence number of a harness message.
     *
     * @param message a message for which {@link #isIntact(Message)} returned {@code true}.
     * @return the number of the message within its stream.
     */
    static long sequence(Message message) {
        return ByteBuffer.wrap(message.getArray(), message.getOffset(), SEQUENCE_BYTES).getLong();
    }

    /**
     * Returns whether a message carries a harness payload that arrived unchanged.
     * <p>
     * A payload too short to hold a sequence number never counts, because the stack's own protocols send many empty
     * messages. A fragment of a harness message counts only if it holds the start of the payload. The sequence number
     * is not checked here; a corrupted one shows as a message out of order.
     * </p>
     *
     * @param message a message passing through the stack.
     * @return {@code true} if the payload holds a sequence number and every following byte follows the pattern.
     */
    public static boolean isIntact(Message message) {
        if (!message.hasArray() || message.getLength() < SEQUENCE_BYTES)
            return false;

        byte[] array = message.getArray();
        int offset = message.getOffset();
        for (int i = SEQUENCE_BYTES; i < message.getLength(); i++) {
            if (array[offset + i] != patternAt(i))
                return false;
        }
        return true;
    }

    /**
     * Returns the payload byte expected at a position.
     * <p>
     * 251 is prime, so a shifted or truncated payload does not match the pattern by chance.
     * </p>
     *
     * @param position the position in the payload.
     * @return the byte expected at that position.
     */
    private static byte patternAt(int position) {
        return (byte) (position % 251);
    }
}
