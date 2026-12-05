package org.openfitnessframework.off.engine.registry;

import java.util.List;
import java.util.Objects;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.engine.spi.Check;

/**
 * One check of the registry, with the answers it gave once at startup.
 *
 * @param check the check
 * @param id the check's id
 * @param version the check's version
 * @param source where the check comes from
 * @param definitions the exact definitions it implements, sorted by id, then digest value; each
 *     document was verified against its digest
 */
public record RegisteredCheck(
    Check check, String id, String version, CheckSource source, List<ArtifactRef> definitions) {

  /** Checks the components and copies the definitions. */
  public RegisteredCheck {
    Objects.requireNonNull(check, "check");
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(version, "version");
    Objects.requireNonNull(source, "source");
    definitions = List.copyOf(definitions);
  }

  /**
   * A short description for problems and logs.
   *
   * @return {@code <id> <version> (<source>)}
   */
  public String describe() {
    return id + " " + version + " (" + source + ")";
  }
}
