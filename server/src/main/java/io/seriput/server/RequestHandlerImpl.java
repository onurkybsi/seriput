package io.seriput.server;

import static io.seriput.server.serialization.request.RequestDeserializer.headerSize;
import static io.seriput.server.serialization.request.RequestDeserializer.keyLength;
import static io.seriput.server.serialization.request.RequestDeserializer.keyType;
import static io.seriput.server.serialization.request.RequestDeserializer.operation;
import static io.seriput.server.serialization.request.RequestDeserializer.valueLength;
import static io.seriput.server.serialization.request.RequestDeserializer.valueType;

import io.seriput.server.core.Cache;
import io.seriput.server.core.Key;
import io.seriput.server.core.Value;
import io.seriput.server.serialization.request.RequestOp;
import io.seriput.server.serialization.response.ResponseSerializer;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

final class RequestHandlerImpl implements RequestHandler {
  private final Cache cache = new Cache();
  private final ArrayList<RequestInterceptor> interceptors = new ArrayList<>();
  private final ResponseSerializer responseSerializer;

  RequestHandlerImpl(ResponseSerializer responseSerializer, List<RequestInterceptor> interceptors) {
    this.responseSerializer = responseSerializer;
    this.interceptors.addAll(interceptors);
  }

  @Override
  public ByteBuffer handle(byte[] requestBuffer, int frameOffset, int frameSize) {
    this.interceptors.forEach(i -> i.before(requestBuffer, frameOffset, frameSize));
    RequestOp operation = operation(requestBuffer, frameOffset);
    int keyLength = keyLength(requestBuffer, frameOffset);
    var response =
        switch (operation) {
          case GET -> get(requestBuffer, frameOffset, keyLength);
          case PUT -> {
            int valueLength = valueLength(requestBuffer, frameOffset);
            yield put(requestBuffer, frameOffset, keyLength, valueLength);
          }
          case DELETE -> delete(requestBuffer, frameOffset, keyLength);
        };
    this.interceptors.forEach(
        i -> i.after(requestBuffer, frameOffset, frameSize, response.asReadOnlyBuffer()));
    return response;
  }

  private ByteBuffer get(byte[] requestBuffer, int frameOffset, int keyLength) {
    var value =
        cache.get(
            keyType(requestBuffer, frameOffset),
            requestBuffer,
            frameOffset + headerSize(),
            keyLength);
    if (value == null) {
      return responseSerializer.notFound();
    } else {
      return responseSerializer.ok(value);
    }
  }

  private ByteBuffer put(byte[] requestBuffer, int frameOffset, int keyLength, int valueLength) {
    int keyOffset = frameOffset + headerSize();
    int valueOffset = keyOffset + keyLength;
    byte[] keyBytes = Arrays.copyOfRange(requestBuffer, keyOffset, valueOffset);
    byte[] valueBytes = Arrays.copyOfRange(requestBuffer, valueOffset, valueOffset + valueLength);
    var key = new Key(keyType(requestBuffer, frameOffset), keyBytes);
    var value = new Value(valueType(requestBuffer, frameOffset), valueBytes);
    cache.put(key, value);
    return responseSerializer.ok();
  }

  private ByteBuffer delete(byte[] requestBuffer, int frameOffset, int keyLength) {
    var value =
        cache.delete(
            keyType(requestBuffer, frameOffset),
            requestBuffer,
            frameOffset + headerSize(),
            keyLength);
    if (value == null) {
      return responseSerializer.notFound();
    } else {
      return responseSerializer.ok();
    }
  }
}
