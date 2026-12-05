package org.openfitnessframework.off.engine.checks.forbidden;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.thetaphi.forbiddenapis.Checker;
import de.thetaphi.forbiddenapis.ForbiddenApiException;
import de.thetaphi.forbiddenapis.Logger;
import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * PROJ-9 AC-24: the forbidden-apis rules that the build runs on {@code off-engine-checks} fail for
 * network and process APIs, and the checks' own classes pass them.
 */
class ForbiddenApisTest {

  private static final File SIGNATURES = new File("src/build/forbidden-apis.txt");

  private final List<String> errors = new ArrayList<>();

  private Checker checker() throws Exception {
    Logger logger =
        new Logger() {
          @Override
          public void error(String msg) {
            errors.add(msg);
          }

          @Override
          public void warn(String msg) {}

          @Override
          public void info(String msg) {}

          @Override
          public void debug(String msg) {}
        };
    Checker checker =
        new Checker(
            logger,
            ForbiddenApisTest.class.getClassLoader(),
            Checker.Option.FAIL_ON_VIOLATION,
            Checker.Option.FAIL_ON_UNRESOLVABLE_SIGNATURES);
    checker.parseSignaturesFile(SIGNATURES);
    return checker;
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "UsesSocket",
        "UsesHttpClient",
        "UsesUrlConnection",
        "UsesProcessBuilder",
        "UsesRuntimeExec"
      })
  void networkAndProcessApisFailTheBuild(String offender) throws Exception {
    Checker checker = checker();
    String name = "Offenders$" + offender + ".class";
    try (InputStream in = Offenders.class.getResourceAsStream(name)) {
      checker.streamReadClassToCheck(in, name);
    }
    assertThatThrownBy(checker::run).isInstanceOf(ForbiddenApiException.class);
    assertThat(String.join("\n", errors)).contains("PROJ-9 AC-24");
  }

  @Test
  void theChecksThemselvesPass() throws Exception {
    Checker checker = checker();
    File classes = new File("target/classes");
    assertThat(classes).isDirectory();
    try (var files = java.nio.file.Files.walk(classes.toPath())) {
      for (java.nio.file.Path file : files.filter(f -> f.toString().endsWith(".class")).toList()) {
        checker.addClassToCheck(file.toFile());
      }
    }
    assertThatCode(checker::run).doesNotThrowAnyException();
    assertThat(errors).isEmpty();
  }
}
