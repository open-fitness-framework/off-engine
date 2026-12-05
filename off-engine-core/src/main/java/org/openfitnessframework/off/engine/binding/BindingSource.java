package org.openfitnessframework.off.engine.binding;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.model.AssetBinding;

/**
 * An asset binding together with where it was taken from.
 *
 * @param binding the binding to verify against
 * @param kind where it was taken from
 * @param signatureVerified whether a signature over the binding was verified; always {@code false}
 *     in this version: {@code verify-binding} compares bytes only
 * @param decisionId the {@code id} of the decision that pinned the request, if one was given
 */
public record BindingSource(
    AssetBinding binding, Kind kind, boolean signatureVerified, @Nullable String decisionId) {

  /** Creates a source. */
  public BindingSource {
    Objects.requireNonNull(binding, "binding");
    Objects.requireNonNull(kind, "kind");
  }

  /** Where a binding was taken from. */
  public enum Kind {
    /** An asset binding document. */
    BINDING("binding"),
    /** The {@code subject} of a fitness report. */
    REPORT("report"),
    /** The {@code subject} of an evaluation request. */
    REQUEST("request");

    private final String jsonName;

    Kind(String jsonName) {
      this.jsonName = jsonName;
    }

    /**
     * Returns the name used in JSON output.
     *
     * @return {@code binding}, {@code report} or {@code request}
     */
    public String jsonName() {
      return jsonName;
    }
  }
}
