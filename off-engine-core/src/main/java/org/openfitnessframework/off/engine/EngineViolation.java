package org.openfitnessframework.off.engine;

import java.util.Objects;
import org.openfitnessframework.off.core.Violation;
import org.openfitnessframework.off.engine.binding.BindingCode;

/**
 * One problem with an input of the engine: an off-core {@link Violation} or a violation with a code
 * of the engine's own (e.g. {@link BindingCode}).
 *
 * <p>off-core's {@code Violation} only carries off-core's closed {@code ViolationCode} enum, so the
 * engine keeps the code as its name: either an off-core {@code ViolationCode} name (e.g. {@code
 * MISSING_MEMBER}, {@code INVALID_URI}) or a name of an engine enum (e.g. {@code EMPTY_SNAPSHOT}).
 * Programs act on {@link #code()}, {@link #input()} and {@link #location()}; {@link #message()} is
 * English text for humans and may change.
 *
 * @param code the violation code, {@code UPPER_SNAKE_CASE}
 * @param input which input the violation concerns: {@value #ASSET_ID}, {@value #REPRESENTATION_ID},
 *     {@value #SNAPSHOT_ID}, {@value #SNAPSHOT}, {@value #MANIFEST}, {@value #BINDING}, {@value
 *     #REPORT}, {@value #REQUEST}, {@value #DECISION}, {@value #ORDER} or {@value #PROFILE}
 * @param location where in the input: a JSON Pointer (RFC 6901) for JSON inputs, the path relative
 *     to the snapshot root ({@code /}-separated) for {@value #SNAPSHOT} entries, {@code ""} for the
 *     input as a whole
 * @param message English description for humans
 */
public record EngineViolation(String code, String input, String location, String message) {

  /** Input: the {@code assetId} given to {@code bind}. */
  public static final String ASSET_ID = "assetId";

  /** Input: the {@code representationId} given to {@code bind}. */
  public static final String REPRESENTATION_ID = "representationId";

  /** Input: the {@code snapshotId} given to {@code bind}. */
  public static final String SNAPSHOT_ID = "snapshotId";

  /** Input: the file or directory being bound or verified. */
  public static final String SNAPSHOT = "snapshot";

  /** Input: the manifest of a directory snapshot. */
  public static final String MANIFEST = "manifest";

  /** Input: an asset binding document. */
  public static final String BINDING = "binding";

  /** Input: a fitness report (compact JWS or decoded credential payload). */
  public static final String REPORT = "report";

  /** Input: an evaluation request. */
  public static final String REQUEST = "request";

  /** Input: a fitness decision. */
  public static final String DECISION = "decision";

  /** Input: an assessment order (PROJ-7). */
  public static final String ORDER = "order";

  /** Input: the fitness profile an order names. */
  public static final String PROFILE = "profile";

  /** Creates a violation; all components are required. */
  public EngineViolation {
    Objects.requireNonNull(code, "code");
    Objects.requireNonNull(input, "input");
    Objects.requireNonNull(location, "location");
    Objects.requireNonNull(message, "message");
  }

  /**
   * Creates a violation with a binding code.
   *
   * @param code the code
   * @param input the input it concerns
   * @param location the location in the input
   * @param message English description
   * @return the violation
   */
  public static EngineViolation of(
      BindingCode code, String input, String location, String message) {
    return new EngineViolation(code.name(), input, location, message);
  }

  /**
   * Creates a violation with a code of the engine.
   *
   * @param code the code
   * @param input the input it concerns
   * @param location the location in the input
   * @param message English description
   * @return the violation
   */
  public static EngineViolation of(OfeCode code, String input, String location, String message) {
    return new EngineViolation(code.name(), input, location, message);
  }

  /**
   * Carries an off-core violation over unchanged: same code name, pointer and message.
   *
   * @param violation the off-core violation
   * @param input the input it concerns
   * @return the violation
   */
  public static EngineViolation of(Violation violation, String input) {
    return new EngineViolation(
        violation.code().name(), input, violation.pointer(), violation.message());
  }
}
