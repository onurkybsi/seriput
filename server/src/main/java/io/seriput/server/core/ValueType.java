package io.seriput.server.core;

/** Represents the value types supported by the current protocol. */
public enum ValueType {
  JSON_UTF8((byte) 0x01);

  private final byte typeId;

  ValueType(byte typeId) {
    this.typeId = typeId;
  }

  public static ValueType fromByte(byte typeId) {
    return switch (typeId) {
      case 0x01 -> JSON_UTF8;
      default -> null;
    };
  }

  public byte typeId() {
    return typeId;
  }
}
