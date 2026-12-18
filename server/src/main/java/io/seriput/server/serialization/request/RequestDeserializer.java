package io.seriput.server.serialization.request;

import io.seriput.server.core.KeyType;
import io.seriput.server.core.ValueType;
import io.seriput.server.exception.ProtocolViolationException;
import java.nio.ByteBuffer;

/** Request deserializer for the Seriput protocol v1. */
public final class RequestDeserializer {
  private static final int HEADER_SIZE =
      1 + 1 + 1 + 4 + 4; // op + keyTypeId + valueTypeId + keyLength + valueLength
  private static final int OP_OFFSET = 0;
  private static final int KEY_TYPE_OFFSET = 1;
  private static final int KEY_LENGTH_OFFSET = 3;
  private static final int VALUE_TYPE_OFFSET = 2;
  private static final int VALUE_LENGTH_OFFSET = 7;

  private RequestDeserializer() {}

  public static int headerSize() {
    return HEADER_SIZE;
  }

  public static RequestOp operation(byte[] buffer, int frameOffset) {
    byte operationId = buffer[frameOffset + OP_OFFSET];
    RequestOp operation = RequestOp.fromByte(operationId);
    assertOrThrow(operation != null, "Unknown request op: " + operationId);
    return operation;
  }

  public static KeyType keyType(byte[] buffer, int frameOffset) {
    int keyTypeOffset = frameOffset + KEY_TYPE_OFFSET;
    KeyType keyType = KeyType.fromByte(buffer[keyTypeOffset]);
    assertOrThrow(keyType != null, "Unknown key type: " + buffer[keyTypeOffset]);
    return keyType;
  }

  public static int keyLength(byte[] buffer, int frameOffset) {
    return toIntBigEndian(buffer, frameOffset + KEY_LENGTH_OFFSET);
  }

  public static ValueType valueType(byte[] buffer, int frameOffset) {
    int valueTypeOffset = frameOffset + VALUE_TYPE_OFFSET;
    ValueType valueType = ValueType.fromByte(buffer[valueTypeOffset]);
    assertOrThrow(valueType != null, "Unknown value type: " + buffer[valueTypeOffset]);
    return valueType;
  }

  public static int valueLength(byte[] buffer, int frameOffset) {
    return toIntBigEndian(buffer, frameOffset + VALUE_LENGTH_OFFSET);
  }

  public static int frameSize(ByteBuffer buffer, int maximumFrameSize) {
    int keyLength = buffer.getInt(buffer.position() + KEY_LENGTH_OFFSET);
    int valueLength = buffer.getInt(buffer.position() + VALUE_LENGTH_OFFSET);
    assertOrThrow(keyLength >= 0, "Negative key length: " + keyLength);
    assertOrThrow(valueLength >= 0, "Negative value length: " + valueLength);
    long frameSize = (long) HEADER_SIZE + keyLength + valueLength;
    assertOrThrow(
        frameSize <= maximumFrameSize,
        "Frame size exceeds maximum: %d > %d".formatted(frameSize, maximumFrameSize));
    return (int) frameSize;
  }

  private static void assertOrThrow(boolean condition, String message) {
    if (!condition) {
      throw new ProtocolViolationException(message);
    }
  }

  private static int toIntBigEndian(byte[] bytes, int startingIx) {
    return ((bytes[startingIx] & 0xFF) << 24)
        | ((bytes[startingIx + 1] & 0xFF) << 16)
        | ((bytes[startingIx + 2] & 0xFF) << 8)
        | ((bytes[startingIx + 3] & 0xFF));
  }
}
