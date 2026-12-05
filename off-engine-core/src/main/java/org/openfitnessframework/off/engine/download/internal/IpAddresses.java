package org.openfitnessframework.off.engine.download.internal;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * Parses IP literals without any name lookup, normalises the historic IPv4 forms ({@code
 * 2130706433}, {@code 0x7f.1}, {@code 0177.0.0.1}) and checks host name syntax.
 */
public final class IpAddresses {

  private IpAddresses() {}

  /**
   * Parses a strict dotted-quad IPv4 address or an IPv6 address (without brackets or zone).
   *
   * @param text the text
   * @return the address, or {@code null} if the text is no such literal
   */
  public static @Nullable InetAddress strictLiteral(String text) {
    if (text.indexOf(':') >= 0) {
      return ipv6(text);
    }
    String[] parts = text.split("\\.", -1);
    if (parts.length != 4) {
      return null;
    }
    byte[] bytes = new byte[4];
    for (int i = 0; i < 4; i++) {
      String part = parts[i];
      if (part.isEmpty() || part.length() > 3 || !part.chars().allMatch(Character::isDigit)) {
        return null;
      }
      if (part.length() > 1 && part.charAt(0) == '0') {
        return null; // ambiguous (octal in some parsers)
      }
      int value = Integer.parseInt(part);
      if (value > 255) {
        return null;
      }
      bytes[i] = (byte) value;
    }
    return address(bytes);
  }

  /**
   * Parses a URL host as an IP address: an IPv6 literal in brackets, or an IPv4 address in any form
   * the classic {@code inet_aton} accepts (one to four parts, each decimal, octal with a leading
   * {@code 0} or hexadecimal with {@code 0x}; the last part fills the remaining bytes).
   *
   * @param host the host as it appears in the URL
   * @return the address, or {@code null} if the host is a name
   */
  public static @Nullable InetAddress urlHost(String host) {
    if (host.startsWith("[") && host.endsWith("]")) {
      return ipv6(host.substring(1, host.length() - 1));
    }
    return looseIpv4(host);
  }

  private static @Nullable InetAddress looseIpv4(String host) {
    String[] parts = host.split("\\.", -1);
    if (parts.length > 4) {
      return null;
    }
    long[] values = new long[parts.length];
    for (int i = 0; i < parts.length; i++) {
      Long value = number(parts[i]);
      if (value == null) {
        return null;
      }
      values[i] = value;
    }
    long result = 0;
    for (int i = 0; i < values.length - 1; i++) {
      if (values[i] > 255) {
        return null;
      }
      result |= values[i] << (8 * (3 - i));
    }
    long last = values[values.length - 1];
    int lastBytes = 4 - (values.length - 1);
    if (last >= (1L << (8 * lastBytes))) {
      return null;
    }
    result |= last;
    byte[] bytes = {
      (byte) (result >>> 24), (byte) (result >>> 16), (byte) (result >>> 8), (byte) result
    };
    return address(bytes);
  }

  private static @Nullable Long number(String part) {
    if (part.isEmpty() || part.length() > 12) {
      return null;
    }
    String lower = part.toLowerCase(Locale.ROOT);
    int radix = 10;
    String digits = lower;
    if (lower.startsWith("0x")) {
      radix = 16;
      digits = lower.substring(2);
      if (digits.isEmpty()) {
        return 0L;
      }
    } else if (lower.length() > 1 && lower.charAt(0) == '0') {
      radix = 8;
      digits = lower.substring(1);
    }
    try {
      long value = Long.parseLong(digits, radix);
      return value < 0 ? null : value;
    } catch (NumberFormatException e) {
      return null;
    }
  }

  private static @Nullable InetAddress ipv6(String text) {
    if (text.isEmpty() || text.indexOf('%') >= 0 || text.indexOf(':') < 0) {
      return null;
    }
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (!(c == ':' || c == '.' || Character.digit(c, 16) >= 0)) {
        return null;
      }
    }
    try {
      // a text with ':' is parsed as a literal and never looked up
      return InetAddress.getByName(text);
    } catch (UnknownHostException e) {
      return null;
    }
  }

  private static InetAddress address(byte[] bytes) {
    try {
      return InetAddress.getByAddress(bytes);
    } catch (UnknownHostException e) {
      throw new IllegalStateException("4 bytes are always an IPv4 address", e);
    }
  }

  /**
   * Checks host name syntax: ASCII labels of letters, digits, {@code -} and {@code _}, separated by
   * dots, at most 253 characters; one trailing dot is allowed.
   *
   * @param host the host name
   * @return the name in lower case without a trailing dot, or {@code null} if it is not valid
   */
  public static @Nullable String hostName(String host) {
    String name = host.endsWith(".") ? host.substring(0, host.length() - 1) : host;
    if (name.isEmpty() || name.length() > 253) {
      return null;
    }
    for (String label : name.split("\\.", -1)) {
      if (label.isEmpty() || label.length() > 63) {
        return null;
      }
      for (int i = 0; i < label.length(); i++) {
        char c = label.charAt(i);
        boolean ok =
            (c >= 'a' && c <= 'z')
                || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9')
                || c == '-'
                || c == '_';
        if (!ok) {
          return null;
        }
      }
    }
    return name.toLowerCase(Locale.ROOT);
  }

  /**
   * Formats an address for messages that may show it (only addresses the user wrote).
   *
   * @param address the address
   * @return dotted quad or IPv6 text in brackets
   */
  public static String display(InetAddress address) {
    String text = address.getHostAddress();
    return text.indexOf(':') >= 0 ? "[" + text + "]" : text;
  }
}
