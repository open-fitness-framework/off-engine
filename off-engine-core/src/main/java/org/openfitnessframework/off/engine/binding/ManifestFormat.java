package org.openfitnessframework.off.engine.binding;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.ArtifactRef;

/**
 * The manifest format v1 artifact: one JSON Schema 2020-12 document with {@code $id} {@value #ID},
 * shipped with the engine, and its {@link ArtifactRef}.
 *
 * <p>The bytes never change for v1; an incompatible change is a new format id.
 *
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §4.3</a>
 */
public final class ManifestFormat {

  /** The id of manifest format v1, also the value of a manifest's {@code format} member. */
  public static final String ID = "https://open-fitness-framework.org/ofe/manifest-format/v1";

  private static final String RESOURCE = "/artifacts/manifest-format-v1.schema.json";

  private static final ManifestFormat V1 = load();

  private final byte[] bytes;
  private final ArtifactRef ref;

  private ManifestFormat(byte[] bytes) {
    this.bytes = bytes;
    this.ref = new ArtifactRef(ID, Digests.sha256(bytes));
  }

  /**
   * Returns manifest format v1.
   *
   * @return the artifact
   */
  public static ManifestFormat v1() {
    return V1;
  }

  /**
   * Returns the schema document.
   *
   * @return a fresh copy of the exact bytes
   */
  public byte[] bytes() {
    return bytes.clone();
  }

  /**
   * Returns the reference that pins the schema: {@code id} {@value #ID}, {@code digest} the SHA-256
   * of exactly {@link #bytes()}.
   *
   * @return the reference
   */
  public ArtifactRef ref() {
    return ref;
  }

  private static ManifestFormat load() {
    try (InputStream in = ManifestFormat.class.getResourceAsStream(RESOURCE)) {
      if (in == null) {
        throw new IllegalStateException("resource " + RESOURCE + " is missing from the engine");
      }
      return new ManifestFormat(in.readAllBytes());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
