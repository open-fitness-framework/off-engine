package org.openfitnessframework.off.engine.cli;

import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.IssuerConfig;
import org.openfitnessframework.off.engine.keys.GeneratedKey;
import org.openfitnessframework.off.engine.keys.HistoryEntry;
import org.openfitnessframework.off.engine.keys.KeyHistory;
import org.openfitnessframework.off.engine.keys.KeyStore;
import org.openfitnessframework.off.engine.keys.LoadedKeys;
import org.openfitnessframework.off.engine.keys.Rotation;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/** {@code ofe keys}: the issuer's signing keys. */
@Command(
    name = "keys",
    description = "Generate, import, rotate and show signing keys; export the JWKS.",
    subcommands = {
      KeysCommand.Generate.class,
      KeysCommand.Import.class,
      KeysCommand.Rotate.class,
      KeysCommand.ExportJwks.class,
      KeysCommand.Show.class
    })
final class KeysCommand {

  /** Options of every {@code keys} command. */
  abstract static class Base implements Callable<Integer> {

    @Spec CommandSpec spec = CommandSpec.create();

    @Mixin ConfigOptions options = new ConfigOptions();

    @Option(names = "--json", description = "Print one JSON document.")
    boolean json;

    PrintWriter out() {
      return spec.commandLine().getOut();
    }

    IssuerConfig issuerConfig() {
      return CliSupport.issuerConfig(spec, options);
    }

    KeyStore store() {
      return CliSupport.keyStore(spec);
    }

    /** The configured history if its file exists, so that new kids never collide with it. */
    KeyHistory historyToAvoid(IssuerConfig config) {
      Path file = config.keyHistory();
      if (file == null || !Files.exists(file)) {
        return KeyHistory.empty();
      }
      return CliSupport.orFail(store().loadHistory(file, config.issuer()));
    }

    void printKey(GeneratedKey key) {
      if (json) {
        out()
            .println(
                CliSupport.json(
                    CliSupport.object(
                        Map.of(
                            "kid", CliSupport.string(key.kid()),
                            "thumbprint", CliSupport.string(key.thumbprint()),
                            "publicJwk", key.publicJwk(),
                            "file", CliSupport.string(key.file().toString())))));
      } else {
        out().println("kid: " + key.kid());
        out().println("thumbprint: " + key.thumbprint());
        out().println("public JWK: " + CliSupport.json(key.publicJwk()));
        out().println("private key written to " + key.file() + " (mode 0600)");
      }
    }
  }

  /** {@code ofe keys generate}: a new private JWK. */
  @Command(
      name = "generate",
      description = {
        "Generate a new ES256 (P-256) key and write it as a private JWK with mode 0600.",
        "The kid is <issuer>#key-<yyyymmdd>-<4 hex>. An existing --out is never overwritten."
      })
  static final class Generate extends Base {

    @Option(names = "--out", required = true, paramLabel = "<file>", description = "New key file.")
    @Nullable Path out;

    @Override
    public Integer call() {
      IssuerConfig config = issuerConfig();
      Path target = java.util.Objects.requireNonNull(out);
      printKey(
          CliSupport.orFail(store().generate(config.issuer(), target, historyToAvoid(config))));
      return 0;
    }
  }

  /** {@code ofe keys import}: a PKCS#8 PEM key as private JWK. */
  @Command(
      name = "import",
      description = {
        "Convert a PKCS#8 P-256 PEM key into a private JWK with a new kid, mode 0600.",
        "An existing --out is never overwritten."
      })
  static final class Import extends Base {

    @Option(
        names = "--pem",
        required = true,
        paramLabel = "<file>",
        description = "PKCS#8 PEM file (BEGIN PRIVATE KEY block).")
    @Nullable Path pem;

    @Option(names = "--out", required = true, paramLabel = "<file>", description = "New key file.")
    @Nullable Path out;

    @Override
    public Integer call() {
      IssuerConfig config = issuerConfig();
      printKey(
          CliSupport.orFail(
              store()
                  .importPem(
                      java.util.Objects.requireNonNull(pem),
                      config.issuer(),
                      java.util.Objects.requireNonNull(out),
                      historyToAvoid(config))));
      return 0;
    }
  }

  /** {@code ofe keys rotate}: moves the current public key into the history. */
  @Command(
      name = "rotate",
      description = {
        "Add the current key's public part to the key history (created if absent).",
        "The new key is the one to configure next; key files are not changed."
      })
  static final class Rotate extends Base {

    @Option(
        names = "--current",
        paramLabel = "<file>",
        description = "Current key file (default: the configured signing key).")
    @Nullable Path current;

    @Option(names = "--new", required = true, paramLabel = "<file>", description = "New key file.")
    @Nullable Path next;

    @Option(
        names = "--history",
        paramLabel = "<file>",
        description = "Key history file (default: the configured key history).")
    @Nullable Path history;

    @Override
    public Integer call() {
      IssuerConfig config = issuerConfig();
      Path currentFile = current != null ? current : config.signingKey();
      Path historyFile = history != null ? history : config.keyHistory();
      List<Problem> missing = new ArrayList<>();
      if (currentFile == null) {
        missing.add(
            new Problem(
                OfeCode.ROTATION_INVALID,
                "option --current",
                "no current key: use --current or configure " + ConfigKey.SIGNING_KEY.fileName()));
      }
      if (historyFile == null) {
        missing.add(
            new Problem(
                OfeCode.ROTATION_INVALID,
                "option --history",
                "no history file: use --history or configure " + ConfigKey.KEY_HISTORY.fileName()));
      }
      if (currentFile == null || historyFile == null) {
        throw new ProblemsException(missing);
      }
      Rotation rotation =
          CliSupport.orFail(
              store()
                  .rotate(
                      config.issuer(),
                      currentFile,
                      java.util.Objects.requireNonNull(next),
                      historyFile));
      HistoryEntry retired = rotation.retired();
      if (json) {
        out()
            .println(
                CliSupport.json(
                    CliSupport.object(
                        Map.of(
                            "old",
                            CliSupport.object(
                                Map.of(
                                    "kid", CliSupport.string(retired.kid()),
                                    "thumbprint", CliSupport.string(retired.thumbprint()))),
                            "new",
                            CliSupport.object(
                                Map.of(
                                    "kid", CliSupport.string(rotation.newKid()),
                                    "thumbprint", CliSupport.string(rotation.newThumbprint()))),
                            "history",
                            CliSupport.string(rotation.history().toString())))));
      } else {
        out().println("old kid: " + retired.kid() + " (thumbprint " + retired.thumbprint() + ")");
        out()
            .println(
                "new kid: " + rotation.newKid() + " (thumbprint " + rotation.newThumbprint() + ")");
        out().println("history: " + rotation.history());
        out().println("Configure the new key next; the old key stays in the JWKS.");
      }
      return 0;
    }
  }

  /** {@code ofe keys export-jwks}: the JWKS as deterministic bytes. */
  @Command(
      name = "export-jwks",
      description = {
        "Write the JWKS (current key and every history key, sorted by kid) as canonical JSON.",
        "To stdout, or to --out (an existing file is never overwritten)."
      })
  static final class ExportJwks extends Base {

    @Option(names = "--out", paramLabel = "<file>", description = "JWKS file.")
    @Nullable Path out;

    @Override
    public Integer call() {
      IssuerConfig config = issuerConfig();
      KeyStore store = store();
      LoadedKeys keys = CliSupport.orFail(store.load(config));
      if (out == null) {
        out().print(new String(keys.jwksBytes(), StandardCharsets.UTF_8));
        out().flush();
      } else {
        CliSupport.orFail(store.exportJwks(keys, out));
        spec.commandLine().getErr().println("ofe: JWKS written to " + out);
      }
      return 0;
    }
  }

  /** {@code ofe keys show}: current and previous keys. */
  @Command(
      name = "show",
      description = "Print the current kid, public JWK and thumbprint, and the history kids.")
  static final class Show extends Base {

    @Override
    public Integer call() {
      LoadedKeys keys = CliSupport.orFail(store().load(issuerConfig()));
      if (json) {
        List<JsonValue> history = new ArrayList<>();
        for (HistoryEntry entry : keys.history().entries()) {
          Map<String, JsonValue> members = new LinkedHashMap<>();
          members.put("kid", CliSupport.string(entry.kid()));
          members.put("thumbprint", CliSupport.string(entry.thumbprint()));
          members.put("createdAt", CliSupport.string(entry.createdAt().toString()));
          members.put("retiredAt", CliSupport.string(entry.retiredAt().toString()));
          history.add(CliSupport.object(members));
        }
        out()
            .println(
                CliSupport.json(
                    CliSupport.object(
                        Map.of(
                            "current",
                            CliSupport.object(
                                Map.of(
                                    "kid", CliSupport.string(keys.current().kid()),
                                    "thumbprint", CliSupport.string(keys.current().thumbprint()),
                                    "publicJwk", keys.current().publicJwk())),
                            "history",
                            new JsonArray(history)))));
      } else {
        out().println("current kid: " + keys.current().kid());
        out().println("thumbprint: " + keys.current().thumbprint());
        out().println("public JWK: " + CliSupport.json(keys.current().publicJwk()));
        out().println("history: " + keys.history().entries().size() + " previous key(s)");
        for (HistoryEntry entry : keys.history().entries()) {
          out()
              .println(
                  "  kid "
                      + entry.kid()
                      + ", thumbprint "
                      + entry.thumbprint()
                      + ", retired "
                      + entry.retiredAt());
        }
      }
      return 0;
    }
  }
}
