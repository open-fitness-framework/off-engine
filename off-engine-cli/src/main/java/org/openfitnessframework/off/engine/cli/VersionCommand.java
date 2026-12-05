package org.openfitnessframework.off.engine.cli;

import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Spec;

/** {@code ofe version}: prints the engine version and the specification version it implements. */
@Command(name = "version", description = "Print the version of ofe and the OFF specification.")
final class VersionCommand implements Callable<Integer> {

  @Spec CommandSpec spec = CommandSpec.create();

  @Override
  public Integer call() {
    spec.commandLine().getOut().println(Ofe.versionLine());
    return 0;
  }
}
