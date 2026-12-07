package org.openfitnessframework.off.engine.registry;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.ArtifactRef;

/**
 * The plug-in manifest format v1 artifact (PROJ-19): one JSON Schema 2020-12 document with {@code
 * $id} {@value #ID}, shipped with the engine, and its {@link ArtifactRef}. Every plug-in JAR
 * declares its checks in {@value #ENTRY} in this format.
 *
 * <p>The bytes never change for v1; an incompatible change is a new format id.
 */
public final class PluginManifestFormat {

  /** The id of plug-in manifest format v1, also the value of a manifest's {@code format}. */
  public static final String ID = "https://open-fitness-framework.org/ofe/plugin-manifest/v1";

  /** The entry of the manifest inside a plug-in JAR. */
  public static final String ENTRY = "META-INF/ofe/plugin-manifest.json";

  /** The largest manifest: 1 MiB. */
  public static final int MAX_BYTES = 1 << 20;

  private static final String RESOURCE = "/artifacts/plugin-manifest-v1.schema.json";

  private static final PluginManifestFormat V1 = load();

  private final byte[] bytes;
  private final ArtifactRef ref;

  private PluginManifestFormat(byte[] bytes) {
    this.bytes = bytes;
    this.ref = new ArtifactRef(ID, Digests.sha256(bytes));
  }

  /**
   * Returns plug-in manifest format v1.
   *
   * @return the artifact
   */
  public static PluginManifestFormat v1() {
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

  private static PluginManifestFormat load() {
    try (InputStream in = PluginManifestFormat.class.getResourceAsStream(RESOURCE)) {
      if (in == null) {
        throw new IllegalStateException("resource " + RESOURCE + " is missing from the engine");
      }
      return new PluginManifestFormat(in.readAllBytes());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
