package org.openfitnessframework.off.engine.download;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;

/**
 * Looks up the addresses of a host name. Downloads resolve each host once per request, check every
 * address and connect only to a checked one, so a lookup that changes between check and connection
 * cannot redirect the connection (DNS rebinding).
 */
@FunctionalInterface
public interface HostResolver {

  /** The system resolver ({@link InetAddress#getAllByName(String)}). */
  HostResolver SYSTEM = host -> List.of(InetAddress.getAllByName(host));

  /**
   * Returns every address of a host name.
   *
   * @param host the host name (never an IP literal)
   * @return the addresses, at least one
   * @throws UnknownHostException if the name cannot be resolved
   */
  List<InetAddress> resolve(String host) throws UnknownHostException;
}
