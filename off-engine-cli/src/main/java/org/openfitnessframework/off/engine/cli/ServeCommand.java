package org.openfitnessframework.off.engine.cli;

import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import org.openfitnessframework.off.engine.server.OfeServer;
import org.openfitnessframework.off.engine.server.ServerConfig;
import picocli.CommandLine.Command;

/**
 * {@code ofe serve}: runs the HTTP service until the process is stopped.
 *
 * <p>Configuration through environment variables: {@code PORT} (default 8080), {@code
 * OFE_DATA_DIR}, {@code OFE_JOB_DIR}.
 */
@Command(
    name = "serve",
    description = {
      "Run the HTTP service on 0.0.0.0:$PORT (default 8080).",
      "Environment: PORT, OFE_DATA_DIR, OFE_JOB_DIR."
    })
final class ServeCommand implements Callable<Integer> {

  @Override
  public Integer call() throws InterruptedException {
    ServerConfig config = ServerConfig.fromEnvironment(System.getenv());
    OfeServer server = OfeServer.start(config);
    CountDownLatch stopped = new CountDownLatch(1);
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(
                () -> {
                  server.close();
                  stopped.countDown();
                },
                "ofe-serve-shutdown"));
    stopped.await();
    return 0;
  }
}
