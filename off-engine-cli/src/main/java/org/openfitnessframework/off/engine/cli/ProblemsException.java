package org.openfitnessframework.off.engine.cli;

import java.io.Serial;
import java.util.List;
import org.openfitnessframework.off.engine.Problem;

/** Ends a command with exit code 2 and prints every problem on stderr. */
final class ProblemsException extends RuntimeException {

  @Serial private static final long serialVersionUID = 1L;

  @SuppressWarnings("serial") // never serialized
  private final List<Problem> problems;

  ProblemsException(List<Problem> problems) {
    super(problems.size() + " problem(s)");
    this.problems = List.copyOf(problems);
  }

  List<Problem> problems() {
    return problems;
  }
}
