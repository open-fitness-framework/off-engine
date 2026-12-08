package org.openfitnessframework.off.engine.spi;

/**
 * The external check protocol the OFE speaks (PROJ-11): checks in any language run as separate
 * processes, get one JSON request on stdin and answer with one JSON response on stdout.
 *
 * <p>The protocol, its request, response and declaration ({@code check.json}) are one versioned
 * JSON Schema 2020-12 document per version, with {@code $id} {@value #V1} (printed by {@code ofe
 * check-protocol}) or {@value #V2} (PROJ-24, printed by {@code ofe check-protocol --version 2}). A
 * declaration chooses its version with {@code protocol}. Version 2 equals version 1 except that a
 * declaration may name artifact parameters, whose verified artifacts the process gets as read-only
 * copies listed in the request. The response carries exactly the result model of {@link
 * CheckResult}; the OFE validates it as it validates the result of a Java check.
 *
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §6.3</a>
 */
public final class ExternalCheckProtocol {

  /**
   * Protocol v1: the value of {@code protocol} in declarations, requests and responses, and the
   * {@code $id} of the protocol schema.
   */
  public static final String V1 = "https://open-fitness-framework.org/ofe/check-protocol/v1";

  /**
   * Protocol v2 (PROJ-24): v1 plus read-only copies of the artifacts a declaration's {@code
   * artifactParameters} point to; the value of {@code protocol} in v2 declarations, requests and
   * responses, and the {@code $id} of the v2 schema.
   */
  public static final String V2 = "https://open-fitness-framework.org/ofe/check-protocol/v2";

  private ExternalCheckProtocol() {}
}
