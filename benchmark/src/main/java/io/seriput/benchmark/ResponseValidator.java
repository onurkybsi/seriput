package io.seriput.benchmark;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;

final class ResponseValidator {
  private static final int HEADER_SIZE = 6;

  private ResponseValidator() {}

  static void readAndValidate(InputStream is, ExpectedResponse expected) throws IOException {
    byte[] headerDst = new byte[HEADER_SIZE];
    readFully(is, headerDst, HEADER_SIZE);
    byte status = headerDst[0];
    if (status != expected.status()) {
      throw new ProtocolException(
          "Unexpected response status: expected %d but was %d"
              .formatted(expected.status(), status));
    }
    byte valueType = headerDst[1];
    if (valueType != expected.valueType()) {
      throw new ProtocolException(
          "Unexpected response value type: expected %d but was %d"
              .formatted(expected.valueType(), valueType));
    }
    int payloadLen =
        ((headerDst[2] & 0xFF) << 24)
            | ((headerDst[3] & 0xFF) << 16)
            | ((headerDst[4] & 0xFF) << 8)
            | (headerDst[5] & 0xFF);
    byte[] expectedPayload = expected.payload();
    if (payloadLen != expectedPayload.length) {
      throw new ProtocolException(
          "Unexpected response length: expected %d but was %d"
              .formatted(expectedPayload.length, payloadLen));
    }
    byte[] payloadDst = new byte[payloadLen];
    readFully(is, payloadDst, payloadLen);
    if (!Arrays.equals(payloadDst, expectedPayload)) {
      throw new ProtocolException("Unexpected response payload");
    }
  }

  private static void readFully(InputStream is, byte[] dest, int len) throws IOException {
    int offset = 0;
    while (offset < len) {
      int read = is.read(dest, offset, len - offset);
      if (read == -1) {
        throw new EOFException(
            "Connection closed after %d of %d response bytes".formatted(offset, len));
      }
      offset += read;
    }
  }
}
