package org.openfitnessframework.off.engine;

import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import org.openfitnessframework.off.core.Validation;

/**
 * The result of an engine operation on user input: either a value or a non-empty list of {@link
 * EngineViolation}s.
 *
 * <p>The engine's counterpart of off-core's {@link Validation}: input problems are returned, never
 * thrown. It exists because the engine reports codes of its own besides off-core's, which
 * off-core's closed {@code ViolationCode} enum cannot carry. I/O failures that say nothing about
 * the input are unchecked exceptions.
 *
 * @param <T> the type of the value
 */
public sealed interface EngineValidation<T> {

  /**
   * Creates a valid result.
   *
   * @param value the value
   * @param <T> the type of the value
   * @return the valid result
   */
  static <T> EngineValidation<T> valid(T value) {
    return new Valid<>(value);
  }

  /**
   * Creates an invalid result.
   *
   * @param violations the violations, at least one
   * @param <T> the type of the missing value
   * @return the invalid result
   * @throws IllegalArgumentException if the list is empty
   */
  static <T> EngineValidation<T> invalid(List<EngineViolation> violations) {
    return new Invalid<>(violations);
  }

  /**
   * Creates an invalid result with one violation.
   *
   * @param violation the violation
   * @param <T> the type of the missing value
   * @return the invalid result
   */
  static <T> EngineValidation<T> invalid(EngineViolation violation) {
    return new Invalid<>(List.of(violation));
  }

  /**
   * Converts an off-core result; every violation keeps its code, pointer and message.
   *
   * @param validation the off-core result
   * @param input the input the violations concern (see {@link EngineViolation#input()})
   * @param <T> the type of the value
   * @return the engine result
   */
  static <T> EngineValidation<T> of(Validation<T> validation, String input) {
    if (validation.isValid()) {
      return new Valid<>(validation.value());
    }
    return new Invalid<>(
        validation.violations().stream().map(v -> EngineViolation.of(v, input)).toList());
  }

  /**
   * Tells whether this result holds a value.
   *
   * @return {@code true} for a valid result
   */
  boolean isValid();

  /**
   * Returns the value.
   *
   * @return the value
   * @throws IllegalStateException if the result is invalid
   */
  T value();

  /**
   * Returns the violations.
   *
   * @return the violations, empty for a valid result
   */
  List<EngineViolation> violations();

  /**
   * Transforms the value of a valid result; an invalid result keeps its violations.
   *
   * @param mapper the transformation
   * @param <R> the new value type
   * @return the transformed result
   */
  <R> EngineValidation<R> map(Function<? super T, ? extends R> mapper);

  /**
   * A valid result.
   *
   * @param value the value
   * @param <T> the type of the value
   */
  record Valid<T>(T value) implements EngineValidation<T> {

    /** Creates a valid result. */
    public Valid {
      Objects.requireNonNull(value, "value");
    }

    @Override
    public boolean isValid() {
      return true;
    }

    @Override
    public List<EngineViolation> violations() {
      return List.of();
    }

    @Override
    public <R> EngineValidation<R> map(Function<? super T, ? extends R> mapper) {
      return new Valid<>(mapper.apply(value));
    }
  }

  /**
   * An invalid result.
   *
   * @param violations the violations, at least one
   * @param <T> the type of the missing value
   */
  record Invalid<T>(List<EngineViolation> violations) implements EngineValidation<T> {

    /**
     * Creates an invalid result.
     *
     * @throws IllegalArgumentException if the list is empty
     */
    public Invalid {
      violations = List.copyOf(violations);
      if (violations.isEmpty()) {
        throw new IllegalArgumentException("an invalid result needs at least one violation");
      }
    }

    @Override
    public boolean isValid() {
      return false;
    }

    @Override
    public T value() {
      throw new IllegalStateException("invalid result has no value: " + violations);
    }

    @Override
    public <R> EngineValidation<R> map(Function<? super T, ? extends R> mapper) {
      return new Invalid<>(violations);
    }
  }
}
