package io.seriput.server.core;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/** A simple thread-safe cache implementation using {@code ConcurrentHashMap} under the hood. */
public final class Cache {
  private static final ConcurrentHashMap<Key, Value> cache = new ConcurrentHashMap<>();
  private final ThreadLocal<LookupKey> lookupKey = ThreadLocal.withInitial(LookupKey::new);

  @SuppressWarnings("unlikely-arg-type")
  public Value get(KeyType type, byte[] buffer, int offset, int length) {
    Objects.requireNonNull(type, "type may not be null!");
    Objects.requireNonNull(buffer, "buffer may not be null!");
    LookupKey key = this.lookupKey.get();
    key.reset(type, buffer, offset, length);
    return cache.get(key); // NOSONAR
  }

  public void put(Key key, Value value) {
    Objects.requireNonNull(key, "key may not be null!");
    Objects.requireNonNull(value, "value may not be null!");
    cache.put(key, value);
  }

  @SuppressWarnings("unlikely-arg-type")
  public Value delete(KeyType type, byte[] buffer, int offset, int length) {
    Objects.requireNonNull(type, "type may not be null!");
    Objects.requireNonNull(buffer, "buffer may not be null!");
    LookupKey key = this.lookupKey.get();
    key.reset(type, buffer, offset, length);
    return cache.remove(key); // NOSONAR
  }

  /**
   * A reusable view of {@link Key} bytes for GET or DELETE requests.
   *
   * <p>Each thread reuses its own instance to look up or remove entries without allocating a new
   * {@link Key} or copying key bytes. Each call to {@code reset} recomputes the hash because the
   * request buffer may contain different bytes even at the same offset and length.
   *
   * <p>The hash must match that of a stored {@link Key} with the same type and bytes. The map calls
   * {@code lookupKey.equals(storedKey)} to compare the bytes directly. This mutable view must never
   * be stored in the map.
   */
  private static final class LookupKey {
    private byte[] buffer;
    private int hash;
    private int length;
    private int offset;
    private KeyType type;

    @Override
    public int hashCode() {
      return this.hash;
    }

    @Override
    public boolean equals(Object obj) {
      if (!(obj instanceof Key key) || this.type != key.type() || this.length != key.length()) {
        return false;
      }
      for (int index = 0; index < this.length; index++) {
        if (this.buffer[this.offset + index] != key.bytes()[index]) {
          return false;
        }
      }
      return true;
    }

    private void reset(KeyType type, byte[] buffer, int offset, int length) {
      this.buffer = buffer;
      this.hash = computeHash(type, buffer, offset, length);
      this.length = length;
      this.offset = offset;
      this.type = type;
    }

    private static int computeHash(KeyType type, byte[] buffer, int offset, int length) {
      int value = 1;
      for (int index = offset; index < offset + length; index++) {
        value = 31 * value + buffer[index];
      }
      return 31 * type.hashCode() + value;
    }
  }
}
