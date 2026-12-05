package org.openfitnessframework.off.engine.cli;

import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.config.IssuerConfig;
import org.openfitnessframework.off.engine.keys.LoadedKeys;
import org.openfitnessframework.off.engine.server.OfeServer;
import org.openfitnessframework.off.engine.server.ServerConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Spec;

/**
 * {@code ofe serve}: runs the HTTP service until the process is stopped.
 *
 * <p>Configuration through environment variables: {@code PORT} (default 8080), {@code
 * OFE_DATA_DIR}, {@code OFE_JOB_DIR}, and the issuer configuration (file, {@code OFE_…} variables,
 * options). When an issuer configuration is given, it is validated, and a configured signing key is
 * loaded and its test signature verified before the service starts.
 */
@Command(
    name = "serve",
    description = {
      "Run the HTTP service on 0.0.0.0:$PORT (default 8080).",
      "Environment: PORT, OFE_DATA_DIR, OFE_JOB_DIR and the OFE_… issuer configuration."
    })
final class ServeCommand implements Callable<Integer> {

  private static final Logger LOG = LoggerFactory.getLogger(ServeCommand.class);

  @Spec CommandSpec spec = CommandSpec.create();

  @Mixin ConfigOptions options = new ConfigOptions();

  @Override
  public Integer call() throws InterruptedException {
    checkIssuerConfiguration();
    ServerConfig config = ServerConfig.fromEnvironment(CliSupport.root(spec).environment());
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

  /**
   * Validates the issuer configuration when one is given; problems end {@code serve} with exit code
   * 2 before the service starts.
   */
  void checkIssuerConfiguration() {
    EffectiveConfig effective = CliSupport.loadConfig(spec, options);
    if (effective.settings().isEmpty()) {
      return;
    }
    IssuerConfig issuer = CliSupport.orFail(IssuerConfig.from(effective));
    if (issuer.signingKey() == null) {
      return;
    }
    LoadedKeys keys = CliSupport.orFail(CliSupport.keyStore(spec).load(issuer));
    LOG.info(
        "keys.loaded: kid {} (thumbprint {}), {} previous key(s); test signature verified",
        keys.current().kid(),
        keys.current().thumbprint(),
        keys.history().entries().size());
  }
}
