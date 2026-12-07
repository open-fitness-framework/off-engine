package org.openfitnessframework.off.engine.publish;

import java.util.Objects;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.engine.binding.ManifestFormat;
import org.openfitnessframework.off.engine.report.CheckConfiguration;
import org.openfitnessframework.off.engine.report.MethodDocument;

/**
 * One artifact of the OFE's own artifact set (PROJ-18 AC-1): an id, its exact bytes and the way it
 * is published to the OFC.
 */
public final class OfeArtifact {

  /** The kinds of artifacts in the set, in publishing order. */
  public enum Kind {
    /** The manifest format, OFC type {@code schema}. */
    SCHEMA("schema", "schema", "application/schema+json"),
    /** The method document, OFC type {@code method}. */
    METHOD("method", "method", "application/json"),
    /** A shipped assertion definition, published with {@code POST v1/definitions}. */
    DEFINITION("definition", "definition", "application/json"),
    /** The pinned check configuration, OFC type {@code configuration}. */
    CONFIGURATION("configuration", "configuration", "application/json");

    private final String text;
    private final String artifactType;
    private final String mediaType;

    Kind(String text, String artifactType, String mediaType) {
      this.text = text;
      this.artifactType = artifactType;
      this.mediaType = mediaType;
    }

    /**
     * The kind as printed.
     *
     * @return e.g. {@code schema}
     */
    public String text() {
      return text;
    }

    /**
     * The OFC artifact type.
     *
     * @return e.g. {@code method}
     */
    public String artifactType() {
      return artifactType;
    }

    /**
     * The media type the artifact is sent with.
     *
     * @return e.g. {@code application/json}
     */
    public String mediaType() {
      return mediaType;
    }
  }

  private final Kind kind;
  private final String id;
  private final byte[] bytes;
  private final String sha256;

  private OfeArtifact(Kind kind, String id, byte[] bytes) {
    this.kind = Objects.requireNonNull(kind, "kind");
    this.id = Objects.requireNonNull(id, "id");
    this.bytes = bytes.clone();
    this.sha256 = Digests.sha256(this.bytes).value();
  }

  /**
   * An artifact.
   *
   * @param kind the kind
   * @param id the id
   * @param bytes the exact bytes
   * @return the artifact
   */
  public static OfeArtifact of(Kind kind, String id, byte[] bytes) {
    return new OfeArtifact(kind, id, bytes);
  }

  /**
   * The manifest format v1 ({@code ofe manifest-format}).
   *
   * @return the artifact
   */
  public static OfeArtifact manifestFormat() {
    return new OfeArtifact(Kind.SCHEMA, ManifestFormat.ID, ManifestFormat.v1().bytes());
  }

  /**
   * The method document v1 ({@code ofe method}).
   *
   * @return the artifact
   */
  public static OfeArtifact method() {
    return new OfeArtifact(Kind.METHOD, MethodDocument.ID, MethodDocument.v1().bytes());
  }

  /**
   * A shipped assertion definition.
   *
   * @param ref the pinned reference
   * @param bytes the exact bytes
   * @return the artifact
   * @throws IllegalArgumentException if the bytes do not have the pinned digest
   */
  public static OfeArtifact definition(ArtifactRef ref, byte[] bytes) {
    OfeArtifact artifact = new OfeArtifact(Kind.DEFINITION, ref.id(), bytes);
    if (!artifact.sha256.equals(ref.digest().value())) {
      throw new IllegalArgumentException("the definition " + ref.id() + " has another digest");
    }
    return artifact;
  }

  /**
   * The pinned check configuration.
   *
   * @param configuration the configuration
   * @return the artifact
   */
  public static OfeArtifact configuration(CheckConfiguration configuration) {
    return new OfeArtifact(Kind.CONFIGURATION, configuration.ref().id(), configuration.bytes());
  }

  /**
   * The kind.
   *
   * @return the kind
   */
  public Kind kind() {
    return kind;
  }

  /**
   * The id.
   *
   * @return the id
   */
  public String id() {
    return id;
  }

  /**
   * The exact bytes.
   *
   * @return a fresh copy
   */
  public byte[] bytes() {
    return bytes.clone();
  }

  /**
   * The SHA-256 hex of the bytes.
   *
   * @return the digest
   */
  public String sha256() {
    return sha256;
  }

  @Override
  public boolean equals(Object o) {
    return o instanceof OfeArtifact other
        && kind == other.kind
        && id.equals(other.id)
        && sha256.equals(other.sha256);
  }

  @Override
  public int hashCode() {
    return Objects.hash(kind, id, sha256);
  }

  @Override
  public String toString() {
    return kind.text + " " + id + " " + sha256;
  }
}
