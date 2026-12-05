package org.openfitnessframework.off.engine.download.internal;

import java.net.InetAddress;

/**
 * The address ranges downloads never reach unless the allowlist covers them (OFF 0.3 §13): IPv4
 * {@code 0.0.0.0/8}, {@code 10.0.0.0/8}, {@code 100.64.0.0/10}, {@code 127.0.0.0/8}, {@code
 * 169.254.0.0/16} (incl. cloud metadata), {@code 172.16.0.0/12}, {@code 192.168.0.0/16}, {@code
 * 224.0.0.0/4} (multicast) and {@code 240.0.0.0/4} (reserved, incl. broadcast); IPv6 {@code ::},
 * {@code ::1}, {@code fe80::/10}, {@code fec0::/10}, {@code fc00::/7}, {@code ff00::/8}, and every
 * IPv6 form that carries an IPv4 address ({@code ::ffff:0:0/96}, {@code ::/96}, {@code
 * 64:ff9b::/96}, {@code 2002::/16}) by that IPv4 address.
 */
public final class AddressPolicy {

  private AddressPolicy() {}

  /**
   * Whether an address is in a blocked range.
   *
   * @param address the address
   * @return {@code true} if downloads must not connect to it (without an allowlist entry)
   */
  public static boolean isBlocked(InetAddress address) {
    byte[] b = address.getAddress();
    if (b.length == 4) {
      return blockedV4(ipv4(b, 0));
    }
    return blockedV6(b);
  }

  private static int ipv4(byte[] b, int offset) {
    return ((b[offset] & 0xff) << 24)
        | ((b[offset + 1] & 0xff) << 16)
        | ((b[offset + 2] & 0xff) << 8)
        | (b[offset + 3] & 0xff);
  }

  private static boolean blockedV4(int v) {
    int first = v >>> 24;
    return first == 0 // 0.0.0.0/8
        || first == 10 // 10.0.0.0/8
        || first == 127 // 127.0.0.0/8
        || (v & 0xFFC00000) == 0x64400000 // 100.64.0.0/10
        || (v & 0xFFFF0000) == 0xA9FE0000 // 169.254.0.0/16
        || (v & 0xFFF00000) == 0xAC100000 // 172.16.0.0/12
        || (v & 0xFFFF0000) == 0xC0A80000 // 192.168.0.0/16
        || first >= 224; // 224.0.0.0/4 multicast, 240.0.0.0/4 reserved incl. broadcast
  }

  private static boolean blockedV6(byte[] b) {
    if (zero(b, 0, 10) && (b[10] & 0xff) == 0xff && (b[11] & 0xff) == 0xff) {
      return blockedV4(ipv4(b, 12)); // ::ffff:0:0/96 IPv4-mapped
    }
    if (zero(b, 0, 12)) {
      return blockedV4(ipv4(b, 12)); // ::/96 incl. :: and ::1 (0.0.0.0/8)
    }
    if (b[0] == 0x00
        && b[1] == 0x64
        && (b[2] & 0xff) == 0xff
        && (b[3] & 0xff) == 0x9b
        && zero(b, 4, 12)) {
      return blockedV4(ipv4(b, 12)); // 64:ff9b::/96 NAT64
    }
    if (b[0] == 0x20 && b[1] == 0x02) {
      return blockedV4(ipv4(b, 2)); // 2002::/16 6to4
    }
    int first = b[0] & 0xff;
    int second = b[1] & 0xff;
    return (first == 0xfe && (second & 0x80) == 0x80) // fe80::/10 and fec0::/10
        || (first & 0xfe) == 0xfc // fc00::/7
        || first == 0xff; // ff00::/8
  }

  private static boolean zero(byte[] b, int from, int to) {
    for (int i = from; i < to; i++) {
      if (b[i] != 0) {
        return false;
      }
    }
    return true;
  }
}
