/**
 * Check SPI of the OFF Engine (OFE): what a check plug-in implements.
 *
 * <p>A check author implements {@link org.openfitnessframework.off.engine.spi.Check} and registers
 * the class in {@code META-INF/services/org.openfitnessframework.off.engine.spi.Check}. The OFE
 * finds built-in checks and checks in the JARs of its configured plug-in directory through {@link
 * java.util.ServiceLoader}; no other source of code is used.
 *
 * <h2>Rules for a check</h2>
 *
 * <ul>
 *   <li>A check declares its own {@link org.openfitnessframework.off.engine.spi.Check#id() id} (an
 *       absolute URI, reported as a tool of the assessment; any other id stops startup with {@code
 *       INVALID_CHECK}), {@link org.openfitnessframework.off.engine.spi.Check#version() version}
 *       and a non-empty set of exact definition {@code ArtifactRef}s (id and digest). For each of
 *       them it supplies the bytes of the {@code AssertionDefinition} document, usually a resource
 *       in its own JAR; the OFE verifies them against the digest at startup ({@code
 *       DEFINITION_NOT_FOUND}, {@code DEFINITION_DIGEST_MISMATCH}, {@code DEFINITION_INVALID}). Two
 *       checks for the same {@code ArtifactRef}, or a check listed twice, stop startup ({@code
 *       DUPLICATE_CHECK}); an unreadable JAR stops it as well ({@code PLUGIN_LOAD_FAILED}).
 *   <li>A statement is matched to a check only by an exact {@code ArtifactRef}. Another digest of
 *       the same definition id, or a similar name, has no check.
 *   <li>{@link org.openfitnessframework.off.engine.spi.Check#execute(CheckContext) execute}
 *       receives a read-only {@link org.openfitnessframework.off.engine.spi.CheckContext}: the
 *       snapshot root, the files it may read (for directory snapshots), the statement's validated
 *       {@code parameters}, the definition, an optional check configuration, an empty output
 *       directory of its own, a deadline and read-only access to pinned artifacts named in its
 *       parameters ({@link org.openfitnessframework.off.engine.spi.ArtifactAccess}: verified bytes
 *       from the configured artifact directories, or "not available"; never a path, nothing
 *       downloaded).
 *   <li>A check returns only a {@link org.openfitnessframework.off.engine.spi.CheckResult}: for a
 *       {@code test} definition an EARL outcome with an optional reason, for a {@code measurement}
 *       definition an execution status with a typed value only for {@code completed}; plus optional
 *       {@code details}, evidence files and limitations. It cannot set the record {@code id},
 *       {@code definition}, {@code parameters} or {@code assertedBy}: the OFE builds the record.
 *   <li>The SPI reuses off-core's model types. A check may additionally supply an off-core {@link
 *       org.openfitnessframework.off.core.definition.DefinitionPlugin} per definition; the OFE runs
 *       it on the final report when the report is built, not when the check runs.
 *   <li>A check must not use the network, start processes or keep global mutable state, and must be
 *       safe to call from several threads at the same time.
 * </ul>
 *
 * <h2>What the OFE makes of a result</h2>
 *
 * <p>A valid result becomes the record as returned; the OFE never turns a valid result into another
 * outcome, also not {@code earl:failed}. Every failure becomes an inconclusive record with a fixed
 * limitation, and nothing of the check's output is kept:
 *
 * <ul>
 *   <li>the check throws (also {@code OutOfMemoryError} or {@code StackOverflowError} where the JVM
 *       can continue) or returns {@code null}: {@code earl:cantTell} with reason {@code
 *       EXECUTION_ERROR} (test) or {@code executionStatus: error} without value (measurement),
 *       limitation {@code CHECK_FAILED};
 *   <li>the check is still running at its deadline: the same record with {@code CHECK_TIMEOUT}; the
 *       thread is interrupted and abandoned, a late result is ignored;
 *   <li>the result has the wrong kind, cannot form a valid record, or fails off-core's generic
 *       record checks (kind, {@code parameterSchema}, value type, unit, range, required details):
 *       the same record with {@code CHECK_OUTPUT_INVALID} and the violation codes;
 *   <li>an evidence file is missing, lies outside the output directory (also through {@code ..} or
 *       a symbolic link), is listed twice, or has an invalid media type or no role: as before,
 *       {@code CHECK_OUTPUT_INVALID};
 *   <li>no check is registered for the definition: {@code earl:untested} or {@code executionStatus:
 *       notExecuted}, limitation {@code NO_CHECK}.
 * </ul>
 *
 * <p>Files in the output directory that the result does not reference are discarded.
 *
 * @see <a
 *     href="https://github.com/open-fitness-framework/off-specification/blob/main/spec/0.3/open-fitness-framework-spec.md">OFF
 *     0.3 draft, §6.3 and §6.4</a>
 */
@NullMarked
package org.openfitnessframework.off.engine.spi;

import org.jspecify.annotations.NullMarked;
