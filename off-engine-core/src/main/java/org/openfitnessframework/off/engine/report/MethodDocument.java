package org.openfitnessframework.off.engine.report;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.ArtifactRef;

/**
 * The OFE's method artifact v1 ({@value #ID}), shipped with the engine, and its {@link
 * ArtifactRef}: how statements are executed, that snapshots are verified against their binding
 * before checks run, the manifest format used (as {@code ArtifactRef}) and the failure semantics of
 * the execution API. Every report names it as {@code assessment.method}.
 *
 * <p>The bytes never change for v1; another behaviour is a new method id.
 *
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §6.2</a>
 */
public final class MethodDocument {

  /** The id of the method v1. */
  public static final String ID = "https://open-fitness-framework.org/ofe/method/v1";

  private static final String RESOURCE = "/artifacts/method-v1.json";

  private static final MethodDocument V1 = load();

  private final byte[] bytes;
  private final ArtifactRef ref;

  private MethodDocument(byte[] bytes) {
    this.bytes = bytes;
    this.ref = new ArtifactRef(ID, Digests.sha256(bytes));
  }

  /**
   * Returns the method v1.
   *
   * @return the artifact
   */
  public static MethodDocument v1() {
    return V1;
  }

  /**
   * Returns the method document (JSON).
   *
   * @return a fresh copy of the exact bytes
   */
  public byte[] bytes() {
    return bytes.clone();
  }

  /**
   * Returns the reference that pins the document: {@code id} {@value #ID}, {@code digest} the
   * SHA-256 of exactly {@link #bytes()}.
   *
   * @return the reference
   */
  public ArtifactRef ref() {
    return ref;
  }

  private static MethodDocument load() {
    try (InputStream in = MethodDocument.class.getResourceAsStream(RESOURCE)) {
      if (in == null) {
        throw new IllegalStateException("resource " + RESOURCE + " is missing from the engine");
      }
      return new MethodDocument(in.readAllBytes());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
