package org.openfitnessframework.off.engine.download;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.download.internal.IpAddresses;

/**
 * The destinations downloads may reach despite the blocked address ranges and the port rule
 * (PROJ-12): host names, optionally with a port, IP addresses and CIDR ranges. Empty by default.
 *
 * <p>Entry forms: {@code data.internal} (the host on any port), {@code data.internal:8443} (only
 * that port), {@code 10.1.2.3} or {@code 10.20.0.0/16} or {@code fd00::/8} (addresses in the range,
 * any port), {@code 10.1.2.3:8443} or {@code [fd00::1]:8443} (that address on that port). Host
 * names match exactly and case-insensitively; there are no wildcards. Instances are immutable.
 */
public final class Allowlist {

  /** One allowlist entry: a host name or an address range, and a port ({@code -1} = any). */
  private static final class Entry {
    private final @Nullable String host;
    private final byte @Nullable [] network;
    private final int prefix;
    private final int port;

    Entry(@Nullable String host, byte @Nullable [] network, int prefix, int port) {
      this.host = host;
      this.network = network;
      this.prefix = prefix;
      this.port = port;
    }

    @Nullable String host() {
      return host;
    }

    byte @Nullable [] network() {
      return network;
    }

    int prefix() {
      return prefix;
    }

    int port() {
      return port;
    }
  }

  private static final Allowlist EMPTY = new Allowlist(List.of(), List.of());

  private final List<Entry> entries;
  private final List<String> texts;

  private Allowlist(List<Entry> entries, List<String> texts) {
    this.entries = List.copyOf(entries);
    this.texts = List.copyOf(texts);
  }

  /**
   * The empty allowlist (the default): only public addresses on port 443.
   *
   * @return the allowlist
   */
  public static Allowlist empty() {
    return EMPTY;
  }

  /**
   * Parses allowlist entries.
   *
   * @param entries the entries, e.g. {@code ["data.internal:8443", "10.20.0.0/16"]}
   * @return the allowlist
   * @throws IllegalArgumentException naming the first invalid entry
   */
  public static Allowlist of(List<String> entries) {
    List<Entry> parsed = new ArrayList<>();
    List<String> texts = new ArrayList<>();
    for (String text : entries) {
      String stripped = text.strip();
      Entry entry = parse(stripped);
      if (entry == null) {
        throw new IllegalArgumentException(
            "invalid allowlist entry \""
                + printable(stripped)
                + "\"; expected a host name, host:port, an IP address or a CIDR range");
      }
      parsed.add(entry);
      texts.add(stripped);
    }
    return parsed.isEmpty() ? EMPTY : new Allowlist(parsed, texts);
  }

  /**
   * The entries as given.
   *
   * @return the entries
   */
  public List<String> entries() {
    return texts;
  }

  /**
   * Whether a host name entry covers the host on the port.
   *
   * @param host the host name in lower case
   * @param port the port
   * @return {@code true} if an entry names the host with this port or without a port
   */
  public boolean coversHost(String host, int port) {
    for (Entry e : entries) {
      if (e.host() != null && e.host().equals(host) && (e.port() < 0 || e.port() == port)) {
        return true;
      }
    }
    return false;
  }

  /**
   * Whether an address entry covers the address on the port.
   *
   * @param address the address
   * @param port the port
   * @return {@code true} if an address or range entry contains the address and allows the port
   */
  public boolean coversAddress(InetAddress address, int port) {
    byte[] bytes = address.getAddress();
    for (Entry e : entries) {
      byte[] network = e.network();
      if (network != null
          && network.length == bytes.length
          && (e.port() < 0 || e.port() == port)
          && inRange(bytes, network, e.prefix())) {
        return true;
      }
    }
    return false;
  }

  /**
   * Whether any address or range entry allows the port, so that a host name on that port may be
   * allowed once its addresses are known.
   *
   * @param port the port
   * @return {@code true} if an address or range entry has this port or no port
   */
  public boolean coversAnyAddressOn(int port) {
    for (Entry e : entries) {
      if (e.network() != null && (e.port() < 0 || e.port() == port)) {
        return true;
      }
    }
    return false;
  }

  private static boolean inRange(byte[] address, byte[] network, int prefix) {
    int full = prefix / 8;
    for (int i = 0; i < full; i++) {
      if (address[i] != network[i]) {
        return false;
      }
    }
    int rest = prefix % 8;
    if (rest == 0) {
      return true;
    }
    int mask = (0xff << (8 - rest)) & 0xff;
    return (address[full] & mask) == (network[full] & mask);
  }

  private static @Nullable Entry parse(String text) {
    if (text.isEmpty()) {
      return null;
    }
    int slash = text.indexOf('/');
    if (slash >= 0) {
      return cidr(text.substring(0, slash), text.substring(slash + 1));
    }
    if (text.startsWith("[")) {
      int close = text.indexOf(']');
      if (close < 0) {
        return null;
      }
      InetAddress address = IpAddresses.strictLiteral(text.substring(1, close));
      if (address == null || address.getAddress().length != 16) {
        return null;
      }
      String rest = text.substring(close + 1);
      if (rest.isEmpty()) {
        return addressEntry(address, -1);
      }
      if (!rest.startsWith(":")) {
        return null;
      }
      int port = port(rest.substring(1));
      return port < 0 ? null : addressEntry(address, port);
    }
    int colons = (int) text.chars().filter(c -> c == ':').count();
    if (colons > 1) {
      InetAddress address = IpAddresses.strictLiteral(text);
      return address == null ? null : addressEntry(address, -1);
    }
    String host = text;
    int port = -1;
    if (colons == 1) {
      int colon = text.indexOf(':');
      host = text.substring(0, colon);
      port = port(text.substring(colon + 1));
      if (port < 0) {
        return null;
      }
    }
    InetAddress address = IpAddresses.strictLiteral(host);
    if (address != null) {
      return addressEntry(address, port);
    }
    String name = IpAddresses.hostName(host);
    if (name == null || IpAddresses.urlHost(name) != null) {
      return null; // not a name, or a numeric form that is not a plain dotted quad
    }
    return new Entry(name, null, 0, port);
  }

  private static Entry addressEntry(InetAddress address, int port) {
    byte[] bytes = address.getAddress();
    return new Entry(null, bytes, bytes.length * 8, port);
  }

  private static @Nullable Entry cidr(String addressText, String prefixText) {
    String plain =
        addressText.startsWith("[") && addressText.endsWith("]")
            ? addressText.substring(1, addressText.length() - 1)
            : addressText;
    InetAddress address = IpAddresses.strictLiteral(plain);
    if (address == null
        || prefixText.isEmpty()
        || prefixText.length() > 3
        || !prefixText.chars().allMatch(Character::isDigit)) {
      return null;
    }
    int prefix = Integer.parseInt(prefixText);
    byte[] bytes = address.getAddress();
    if (prefix > bytes.length * 8) {
      return null;
    }
    return new Entry(null, bytes, prefix, -1);
  }

  private static int port(String text) {
    if (text.isEmpty() || text.length() > 5 || !text.chars().allMatch(Character::isDigit)) {
      return -1;
    }
    int port = Integer.parseInt(text);
    return port >= 1 && port <= 65535 ? port : -1;
  }

  private static String printable(String text) {
    String cut = text.length() > 64 ? text.substring(0, 64) + "…" : text;
    return cut.replaceAll("\\p{Cntrl}", "?");
  }

  @Override
  public boolean equals(@Nullable Object o) {
    return o instanceof Allowlist other && texts.equals(other.texts);
  }

  @Override
  public int hashCode() {
    return texts.hashCode();
  }

  @Override
  public String toString() {
    return "Allowlist" + texts;
  }
}
