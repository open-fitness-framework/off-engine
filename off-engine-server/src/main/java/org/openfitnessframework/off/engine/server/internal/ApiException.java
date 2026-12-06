package org.openfitnessframework.off.engine.server.internal;

import java.util.List;
import java.util.Map;
import org.openfitnessframework.off.engine.EngineViolation;

/**
 * An expected error answer of the HTTP API, written as problem JSON by the exception handler.
 *
 * <p>The message is the problem's {@code detail} and goes to the client: it never contains file
 * paths, internal host names, record contents or tokens.
 */
public final class ApiException extends RuntimeException {

  /** Serialization version. */
  private static final long serialVersionUID = 1L;

  /** The problem code. */
  private final ServiceCode code;

  private final transient List<EngineViolation> violations;
  private final transient Map<String, String> headers;

  /**
   * Creates the error.
   *
   * @param code the problem code
   * @param detail the detail for the client
   */
  public ApiException(ServiceCode code, String detail) {
    this(code, detail, List.of(), Map.of());
  }

  /**
   * Creates the error.
   *
   * @param code the problem code
   * @param detail the detail for the client
   * @param violations the violations of the order
   * @param headers extra response headers (e.g. {@code Retry-After})
   */
  public ApiException(
      ServiceCode code,
      String detail,
      List<EngineViolation> violations,
      Map<String, String> headers) {
    super(detail, null, false, false);
    this.code = code;
    this.violations = List.copyOf(violations);
    this.headers = Map.copyOf(headers);
  }

  /**
   * The problem code.
   *
   * @return the code
   */
  public ServiceCode code() {
    return code;
  }

  /**
   * The violations.
   *
   * @return the violations, possibly empty
   */
  public List<EngineViolation> violations() {
    return violations;
  }

  /**
   * Extra response headers.
   *
   * @return the headers
   */
  public Map<String, String> headers() {
    return headers;
  }
}
