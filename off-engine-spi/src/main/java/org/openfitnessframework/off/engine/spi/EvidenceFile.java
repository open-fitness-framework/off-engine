package org.openfitnessframework.off.engine.spi;

import org.openfitnessframework.off.core.model.EvidenceRole;

/**
 * An evidence file a check wrote into its output directory and references in its result (OFF 0.3
 * §6.4).
 *
 * <p>The OFE checks the reference after the check returned: the path must be relative, stay inside
 * the output directory (also after symbolic links), name an existing regular file, and be listed
 * only once; the media type must be a valid {@code type/subtype}; the role must be set. Otherwise
 * the record is replaced ({@code CHECK_OUTPUT_INVALID}).
 *
 * @param path the path relative to {@link CheckContext#outputDirectory()}, with {@code /} as
 *     separator, e.g. {@code report.csv}
 * @param mediaType the media type, e.g. {@code text/csv}
 * @param role the role of the evidence
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §6.4</a>
 */
public record EvidenceFile(String path, String mediaType, EvidenceRole role) {}
