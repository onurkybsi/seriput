package io.seriput.server.core;

import java.util.Arrays;

/**
 * A stored cache key identified by its type and the contents of its entire byte array.
 *
 * <p>The constructor takes ownership of the array and computes the hash once. The array must not be
 * modified after construction.
 */
public final class Key {
  private final byte[] bytes;
  private final int hash;
  private final KeyType type;

  public Key(KeyType type, byte[] bytes) {
    this.bytes = bytes;
    this.hash = 31 * type.hashCode() + Arrays.hashCode(bytes);
    this.type = type;
  }

  @Override
  public boolean equals(Object obj) {
    return obj instanceof Key key && this.type == key.type && Arrays.equals(this.bytes, key.bytes);
  }

  @Override
  public int hashCode() {
    return this.hash;
  }

  KeyType type() {
    return this.type;
  }

  byte[] bytes() {
    return this.bytes;
  }

  int length() {
    return this.bytes.length;
  }
}
