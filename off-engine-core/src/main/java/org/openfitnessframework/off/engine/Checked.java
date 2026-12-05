package org.openfitnessframework.off.engine;

import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * The result of reading or checking something: either a value or the complete list of problems.
 *
 * @param <T> the type of the value
 */
public final class Checked<T> {

  private final @Nullable T value;
  private final List<Problem> problems;

  private Checked(@Nullable T value, List<Problem> problems) {
    this.value = value;
    this.problems = List.copyOf(problems);
  }

  /**
   * A successful result.
   *
   * @param value the value
   * @param <T> the type of the value
   * @return the result
   */
  public static <T> Checked<T> ok(T value) {
    return new Checked<>(Objects.requireNonNull(value, "value"), List.of());
  }

  /**
   * A failed result.
   *
   * @param problems at least one problem
   * @param <T> the type of the value
   * @return the result
   * @throws IllegalArgumentException if {@code problems} is empty
   */
  public static <T> Checked<T> failed(List<Problem> problems) {
    if (problems.isEmpty()) {
      throw new IllegalArgumentException("a failed result needs at least one problem");
    }
    return new Checked<>(null, problems);
  }

  /**
   * A failed result with one problem.
   *
   * @param code the code
   * @param source the source
   * @param message the message
   * @param <T> the type of the value
   * @return the result
   */
  public static <T> Checked<T> failed(OfeCode code, String source, String message) {
    return failed(List.of(new Problem(code, source, message)));
  }

  /**
   * Whether there is a value.
   *
   * @return {@code true} if there are no problems
   */
  public boolean isOk() {
    return problems.isEmpty();
  }

  /**
   * The value.
   *
   * @return the value
   * @throws IllegalStateException if the result failed
   */
  public T value() {
    if (value == null) {
      throw new IllegalStateException("the result failed: " + problems);
    }
    return value;
  }

  /**
   * The problems.
   *
   * @return the problems, empty if the result is ok
   */
  public List<Problem> problems() {
    return problems;
  }

  /**
   * Transforms the value of a successful result.
   *
   * @param mapper the transformation
   * @param <R> the new type
   * @return the transformed result, or the same problems
   */
  public <R> Checked<R> map(Function<? super T, ? extends R> mapper) {
    return value == null ? new Checked<>(null, problems) : Checked.ok(mapper.apply(value));
  }

  @Override
  public String toString() {
    return value == null ? "Checked" + problems : "Checked[" + value + "]";
  }
}
