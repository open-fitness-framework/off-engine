package org.openfitnessframework.off.engine.checks;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.engine.checks.completeness.AttributeCompletenessCheck;
import org.openfitnessframework.off.engine.checks.schema.SchemaConformityCheck;
import org.openfitnessframework.off.engine.spi.Check;
import org.openfitnessframework.off.engine.spi.CheckContext;
import org.openfitnessframework.off.engine.spi.CheckResult;

/**
 * Runs one check on one file in its own JVM, for the heap test (PROJ-9 AC-10). Arguments: {@code
 * schema|completeness}, the snapshot file, the schema file (for schema conformity), the output
 * directory. Prints the result.
 */
public final class LargeDatasetRun {

  private LargeDatasetRun() {}

  /**
   * Runs the check.
   *
   * @param args the arguments
   * @throws Exception on failure
   */
  public static void main(String[] args) throws Exception {
    Path snapshot = Path.of(args[1]);
    Path output = Files.createDirectories(Path.of(args[3]));
    byte[] schema = Files.readAllBytes(Path.of(args[2]));
    ArtifactRef schemaRef =
        new ArtifactRef("https://schemas.example.org/large", Digests.sha256(schema));
    Check check;
    ArtifactRef definition;
    String parameters;
    if (args[0].equals("schema")) {
      check = new SchemaConformityCheck();
      definition = OfeDefinitions.SCHEMA_CONFORMITY;
      parameters =
          "{\"schema\":"
              + new String(Jcs.write(schemaRef.toJson()).value(), StandardCharsets.UTF_8)
              + "}";
    } else {
      check = new AttributeCompletenessCheck();
      definition = OfeDefinitions.ATTRIBUTE_COMPLETENESS;
      parameters = "{\"attribute\":\"height\"}";
    }
    CheckContext context =
        new CheckContext(
            snapshot,
            List.of(),
            (JsonObject) OffJson.parse(parameters.getBytes(StandardCharsets.UTF_8)).value(),
            definition,
            CheckHarness.definition(check, definition),
            null,
            output,
            Instant.now().plusSeconds(600),
            ref -> ref.equals(schemaRef) ? Optional.of(schema.clone()) : Optional.empty());
    CheckResult result = check.execute(context);
    System.out.println(
        switch (result) {
          case CheckResult.Test test -> test.outcome().specName() + " " + test.limitations();
          case CheckResult.Measurement m ->
              m.status().specName() + " " + (m.value() == null ? "-" : m.value().value());
        });
    System.out.println("maxMemory " + Runtime.getRuntime().maxMemory());
  }
}
