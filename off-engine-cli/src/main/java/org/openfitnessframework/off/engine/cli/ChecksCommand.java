package org.openfitnessframework.off.engine.cli;

import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.registry.CheckSource;
import org.openfitnessframework.off.engine.registry.PluginAllowlist;
import org.openfitnessframework.off.engine.registry.PluginJar;
import org.openfitnessframework.off.engine.registry.PluginLoading;
import org.openfitnessframework.off.engine.registry.RegisteredCheck;
import org.openfitnessframework.off.engine.runner.ExternalCheck;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/** {@code ofe checks}: the registered checks. */
@Command(
    name = "checks",
    description = "Show the registered checks.",
    subcommands = {ChecksCommand.ListChecks.class})
final class ChecksCommand {

  /**
   * {@code ofe checks list}: every registered check with id, version, implemented definitions and
   * source (built-in, plug-in JAR with its SHA-256, or {@code external: <directory>} for an
   * external check), plus the registry digest. Plug-in JARs are read from their manifests only and
   * none of their code runs (PROJ-19 AC-16); {@code --verify} loads their classes on purpose and
   * checks them against the manifests (AC-17). Each plug-in JAR is listed with the exact allowlist
   * entry that approves it ({@code sha-256:<hex>}) and its status ({@code allowed}, {@code not
   * allowed}, {@code no allowlist}); without {@code --verify} the allowlist never fails the command
   * (PROJ-21 AC-9), with {@code --verify} an unlisted JAR exits 2 with {@code PLUGIN_NOT_ALLOWED}
   * before any class is loaded (AC-10). A registry problem (missing plug-in directory, invalid
   * manifest, definition digest mismatch, duplicate check, manifest mismatch, …) exits 2 with every
   * problem on stderr.
   */
  @Command(
      name = "list",
      mixinStandardHelpOptions = true,
      versionProvider = Ofe.Version.class,
      description = {
        "List every registered check with id, version, definitions (id and digest) and source",
        "(built-in, plug-in JAR file name with its SHA-256, or external: <check directory>),",
        "plus the registry digest. Plug-in JARs are read from their manifests",
        "(META-INF/ofe/plugin-manifest.json) only; none of their code runs. Each plug-in JAR is",
        "listed with its pluginAllowlist entry (sha-256:<hex>) and its status: allowed,",
        "not allowed or no allowlist. Each external check also shows its protocol version",
        "(v1 or v2) and, for v2, its artifactParameters (JSON Pointers)."
      })
  static final class ListChecks implements Callable<Integer> {

    @Spec CommandSpec spec = CommandSpec.create();

    @Mixin ConfigOptions options = new ConfigOptions();

    @Option(names = "--json", description = "Print one JSON document.")
    boolean json;

    @Option(
        names = "--verify",
        description = {
          "Also load the plug-in classes and check that they match their manifests",
          "(PLUGIN_MANIFEST_MISMATCH, exit 2). This RUNS PLUGIN CODE in this process.",
          "With pluginAllowlist, an unlisted JAR exits 2 (PLUGIN_NOT_ALLOWED) before any class",
          "is loaded."
        })
    boolean verify;

    @Override
    public Integer call() {
      EffectiveConfig config = CliSupport.loadConfig(spec, options);
      // PROJ-21: --verify enforces the allowlist like every command that loads plug-in classes;
      // without --verify the allowlist is only reported, so unlisted JARs can be inspected
      CheckRegistry registry =
          verify
              ? CliSupport.checkRegistry(config, PluginLoading.LOAD_CLASSES)
              : CliSupport.warnAllowlistUnused(CliSupport.orFail(CheckRegistry.inspect(config)));
      PrintWriter out = spec.commandLine().getOut();
      if (json) {
        out.println(CliSupport.json(toJson(registry)));
      } else {
        print(out, registry);
      }
      return 0;
    }

    private static void print(PrintWriter out, CheckRegistry registry) {
      out.println(
          "registry digest: " + registry.digest().algorithm() + " " + registry.digest().value());
      out.println(registry.checks().size() + " check(s)");
      for (RegisteredCheck check : registry.checks()) {
        String jar =
            registry.jarDigest(check).map(d -> " " + d.algorithm() + ":" + d.value()).orElse("");
        out.println(check.id() + " " + check.version() + "  [" + check.source() + jar + "]");
        if (check.check() instanceof ExternalCheck external) {
          String pointers =
              external.artifactParameters().isEmpty()
                  ? ""
                  : "  artifactParameters: " + String.join(", ", external.artifactParameters());
          out.println("  protocol v" + external.protocol().version() + pointers);
        }
        for (ArtifactRef ref : check.definitions()) {
          out.println(
              "  " + ref.id() + "  " + ref.digest().algorithm() + " " + ref.digest().value());
        }
      }
      if (!registry.pluginJars().isEmpty()) {
        out.println(registry.pluginJars().size() + " plug-in JAR(s)");
        for (PluginJar jar : registry.pluginJars()) {
          out.println(
              jar.fileName()
                  + "  "
                  + PluginAllowlist.entry(jar.sha256())
                  + "  "
                  + registry.allowlistStatus(jar));
        }
      }
    }

    private static JsonValue toJson(CheckRegistry registry) {
      List<JsonValue> checks = new ArrayList<>();
      for (RegisteredCheck check : registry.checks()) {
        Map<String, JsonValue> members = new LinkedHashMap<>();
        members.put("id", CliSupport.string(check.id()));
        members.put("version", CliSupport.string(check.version()));
        CheckSource source = check.source();
        members.put(
            "source",
            CliSupport.string(
                source.isBuiltIn() ? "built-in" : source.isExternal() ? "external" : "plug-in"));
        String jar = source.jarFileName();
        if (jar != null) {
          members.put("jar", CliSupport.string(jar));
        }
        registry.jarDigest(check).ifPresent(d -> members.put("jarDigest", d.toJson()));
        String directory = source.externalDirectory();
        if (directory != null) {
          members.put("directory", CliSupport.string(directory));
        }
        if (check.check() instanceof ExternalCheck external) {
          members.put("protocol", CliSupport.string(external.protocol().id()));
          members.put(
              "protocolVersion",
              new org.openfitnessframework.off.core.json.JsonNumber(
                  Integer.toString(external.protocol().version())));
          if (external.protocol().version() >= 2) {
            members.put(
                "artifactParameters",
                new JsonArray(
                    external.artifactParameters().stream()
                        .map(p -> (JsonValue) CliSupport.string(p))
                        .toList()));
          }
        }
        members.put(
            "definitions",
            new JsonArray(check.definitions().stream().map(r -> (JsonValue) r.toJson()).toList()));
        checks.add(CliSupport.object(members));
      }
      Map<String, JsonValue> root = new LinkedHashMap<>();
      root.put("registryDigest", registry.digest().toJson());
      root.put("checks", new JsonArray(checks));
      List<JsonValue> jars = new ArrayList<>();
      for (PluginJar jar : registry.pluginJars()) {
        Map<String, JsonValue> members = new LinkedHashMap<>();
        members.put("file", CliSupport.string(jar.fileName()));
        members.put("entry", CliSupport.string(PluginAllowlist.entry(jar.sha256())));
        members.put("status", CliSupport.string(registry.allowlistStatus(jar)));
        jars.add(CliSupport.object(members));
      }
      root.put("pluginJars", new JsonArray(jars));
      return CliSupport.object(root);
    }
  }
}
