package org.openfitnessframework.off.engine.publish;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.report.CheckConfiguration;

/**
 * The OFE's own artifact set (PROJ-18 AC-1, AC-2): the manifest format, the method document, the
 * definitions the OFE ships and, when set, the pinned check configuration, in publishing order.
 * Nothing else: no profiles, schemas or codelists of the artifact directories and no definitions of
 * plug-ins or external checks.
 *
 * @param artifacts the artifacts in publishing order, each once
 */
public record ArtifactSet(List<OfeArtifact> artifacts) {

  /** Copies the list. */
  public ArtifactSet {
    artifacts = List.copyOf(artifacts);
  }

  /**
   * Builds the set.
   *
   * @param definitions the definitions the OFE ships (a definition given twice with the same bytes
   *     is one artifact, EC-3)
   * @param configuration the pinned check configuration, or {@code null} without one (EC-1)
   * @return the set
   */
  public static ArtifactSet of(
      List<OfeArtifact> definitions, @Nullable CheckConfiguration configuration) {
    List<OfeArtifact> list = new ArrayList<>();
    list.add(OfeArtifact.manifestFormat());
    list.add(OfeArtifact.method());
    definitions.stream()
        .filter(d -> d.kind() == OfeArtifact.Kind.DEFINITION)
        .distinct()
        .sorted(Comparator.comparing(OfeArtifact::id))
        .forEach(list::add);
    if (configuration != null) {
      list.add(OfeArtifact.configuration(configuration));
    }
    return new ArtifactSet(list);
  }
}
