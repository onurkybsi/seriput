package io.seriput.server.serialization.request;

/** Represents the operation requested by the client. */
public enum RequestOp {
  GET(0x01),
  PUT(0x02),
  DELETE(0x03);

  private final byte op;

  RequestOp(int op) {
    this.op = (byte) op;
  }

  static RequestOp fromByte(byte op) {
    return switch (op) {
      case 0x01 -> GET;
      case 0x02 -> PUT;
      case 0x03 -> DELETE;
      default -> null;
    };
  }

  byte op() {
    return op;
  }
}
