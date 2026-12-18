package io.seriput.server;

import java.nio.ByteBuffer;

public interface RequestHandler {
  /**
   * Handles the request frame at the given position in a shared buffer.
   *
   * @param requestBuffer buffer containing the request frame
   * @param frameOffset offset of the request frame in {@code requestBuffer}
   * @param frameSize size of the request frame
   * @return server response
   * @implSpec Implementations must treat the entire {@code requestBuffer} as read-only, including
   *     bytes outside the request frame. They must handle exceptions internally and return an
   *     {@code INTERNAL_ERROR} response if an exception occurs.
   */
  ByteBuffer handle(byte[] requestBuffer, int frameOffset, int frameSize);
}
