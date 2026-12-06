package org.openfitnessframework.off.engine.spi;

/**
 * The external check protocol the OFE speaks (PROJ-11): checks in any language run as separate
 * processes, get one JSON request on stdin and answer with one JSON response on stdout.
 *
 * <p>The protocol, its request, response and declaration ({@code check.json}) are one versioned
 * JSON Schema 2020-12 document with {@code $id} {@value #V1}, printed by {@code ofe
 * check-protocol}. The response carries exactly the result model of {@link CheckResult}; the OFE
 * validates it as it validates the result of a Java check.
 *
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §6.3</a>
 */
public final class ExternalCheckProtocol {

  /**
   * Protocol v1: the value of {@code protocol} in declarations, requests and responses, and the
   * {@code $id} of the protocol schema.
   */
  public static final String V1 = "https://open-fitness-framework.org/ofe/check-protocol/v1";

  private ExternalCheckProtocol() {}
}
