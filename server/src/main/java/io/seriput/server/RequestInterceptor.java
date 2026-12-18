package io.seriput.server;

import java.nio.ByteBuffer;

/**
 * Interceptor for request processing in the Seriput server.
 *
 * <p>Note that interceptors <b>MUST NOT</b> modify or retain the request or response payloads! The
 * request buffer is owned by {@link SeriputConnection} and may be reused as soon as the callback
 * returns.
 */
interface RequestInterceptor {
  /**
   * Intercepts the given request payload before processing.
   *
   * @param requestBuffer buffer containing the request frame
   * @param frameOffset offset of the request frame in {@code requestBuffer}
   * @param frameSize size of the request frame
   */
  void before(byte[] requestBuffer, int frameOffset, int frameSize);

  /**
   * Intercepts the given request payload after processing.
   *
   * @param requestBuffer buffer containing the request frame
   * @param frameOffset offset of the request frame in {@code requestBuffer}
   * @param frameSize size of the request frame
   * @param responsePayload read-only buffer containing the full response
   */
  void after(byte[] requestBuffer, int frameOffset, int frameSize, ByteBuffer responsePayload);
}
