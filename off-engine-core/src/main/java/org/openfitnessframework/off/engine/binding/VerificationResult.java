package org.openfitnessframework.off.engine.binding;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.core.model.DigestKind;

/**
 * The result of verifying data against an asset binding. It compares bytes only, never ids or
 * signatures.
 *
 * @param match whether the data is exactly the bound data
 * @param digestKind the kind of the binding
 * @param expected the digest of the binding
 * @param actual the digest computed from the data: of the file for {@code content}, of the rebuilt
 *     manifest for {@code manifest} without a given manifest; {@code null} when a manifest was
 *     given (the comparison is then per file), or when the directory contains entries no manifest
 *     can list (links, special files, names that are not UTF-8)
 * @param differences the per-file differences; only when a manifest was given
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §4.4</a>
 */
public record VerificationResult(
    boolean match,
    DigestKind digestKind,
    Digest expected,
    @Nullable Digest actual,
    @Nullable ManifestDifferences differences) {

  /** Creates a result. */
  public VerificationResult {
    Objects.requireNonNull(digestKind, "digestKind");
    Objects.requireNonNull(expected, "expected");
  }
}
