/**
 * Check SPI of the OFF Engine (OFE): what a check plug-in implements.
 *
 * <p>A check author implements {@link org.openfitnessframework.off.engine.spi.Check} and registers
 * the class in {@code META-INF/services/org.openfitnessframework.off.engine.spi.Check}. The OFE
 * finds built-in checks and checks in the JARs of its configured plug-in directory through {@link
 * java.util.ServiceLoader}; no other source of code is used. Every plug-in JAR also carries a
 * plug-in manifest (below), from which the OFE registers its checks without running any of its
 * code.
 *
 * <h2>The plug-in manifest</h2>
 *
 * <p>A plug-in JAR must contain the file {@code META-INF/ofe/plugin-manifest.json} (at most 1 MiB,
 * UTF-8 JSON). Its format is plug-in manifest format v1, id {@code
 * https://open-fitness-framework.org/ofe/plugin-manifest/v1}; {@code ofe plugin-manifest} prints
 * its JSON Schema and {@code ofe plugin-manifest --ref} its {@code ArtifactRef}. The manifest has
 * exactly the members:
 *
 * <ul>
 *   <li>{@code format}: the format id above;
 *   <li>{@code checks}: a non-empty array with one entry per check of the JAR, each with exactly
 *       {@code id} (the check's absolute URI), {@code version} (non-blank) and {@code definitions}:
 *       a non-empty array of entries with exactly {@code definition} (the {@code ArtifactRef}, id
 *       and {@code digest} with {@code algorithm} {@code sha-256} and a lowercase hex {@code
 *       value}), {@code path} (the definition document inside the JAR: a relative path with {@code
 *       /}, without {@code .} or {@code ..} segments) and {@code definitionPlugin} ({@code true} if
 *       the check supplies a {@code DefinitionPlugin} for this definition).
 * </ul>
 *
 * <p>Example for one check with one definition:
 *
 * <pre>{@code
 * {"format": "https://open-fitness-framework.org/ofe/plugin-manifest/v1",
 *  "checks": [{"id": "https://example.org/checks/topology", "version": "1.0.0",
 *    "definitions": [{"definition": {"id": "https://example.org/defs/topology/1.0",
 *        "digest": {"algorithm": "sha-256", "value": "<64 hex digits>"}},
 *      "path": "definitions/topology-1.0.json", "definitionPlugin": false}]}]}
 * }</pre>
 *
 * <p>The rules, with the code that stops startup:
 *
 * <ul>
 *   <li>A JAR without a manifest, with one that does not validate against the format or is larger
 *       than 1 MiB, or that is not a readable JAR: {@code PLUGIN_MANIFEST_INVALID}, naming the JAR.
 *       The OFE never starts with a part of the plug-ins.
 *   <li>Each definition document is read from the JAR at its {@code path} ({@code openDefinition}
 *       is not used for plug-in JARs) and verified against the digest: a missing entry {@code
 *       DEFINITION_NOT_FOUND}, other bytes {@code DEFINITION_DIGEST_MISMATCH}, an invalid document
 *       {@code DEFINITION_INVALID}. {@code INVALID_CHECK} and {@code DUPLICATE_CHECK} apply to the
 *       entries as to checks.
 *   <li>Consistency rule: wherever the classes are loaded (the check runner, {@code ofe assess},
 *       {@code checks.runner=local}, {@code ofe checks list --verify}), each check's {@link
 *       org.openfitnessframework.off.engine.spi.Check#id() id}, {@link
 *       org.openfitnessframework.off.engine.spi.Check#version() version}, {@link
 *       org.openfitnessframework.off.engine.spi.Check#definitions() definitions} and, per
 *       definition, whether {@link
 *       org.openfitnessframework.off.engine.spi.Check#definitionPlugin(org.openfitnessframework.off.core.model.ArtifactRef)
 *       definitionPlugin} returns a plug-in must equal its manifest entry, and every check of the
 *       service file must have exactly one entry and every entry exactly one check; otherwise
 *       {@code PLUGIN_MANIFEST_MISMATCH}, naming the JAR and the check. Run {@code ofe checks list
 *       --verify --plugin-dir <dir>} to test a JAR before installing it (this runs its code).
 *   <li>A {@code DefinitionPlugin} that throws replaces only its record: {@code
 *       CHECK_OUTPUT_INVALID} with the code {@code DEFINITION_PLUGIN_FAILED}; the report is still
 *       issued.
 * </ul>
 *
 * <p>The registry digest covers the SHA-256 of every plug-in JAR file, so the OFE and the check
 * runner match only with the same JAR bytes.
 *
 * <h2>Where plug-in code runs (trust model)</h2>
 *
 * <p>With the check runner ({@code ofe serve}, the default {@code checks.runner=remote}), plug-in
 * code runs only in the runner: the OFE process reads the manifests and definition documents as zip
 * entries and never loads a plug-in class; the runner also runs the {@code DefinitionPlugin}s on
 * the final report. In the CLI ({@code ofe assess}, {@code ofe checks list --verify}) and with
 * {@code checks.runner=local}, all plug-in code runs in the process that holds the signing key, and
 * the OFE logs the warning {@code checks.plugins_in_process}. Installing a plug-in JAR is a trust
 * decision.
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
 *       DUPLICATE_CHECK}); a plug-in JAR whose classes cannot be loaded stops it as well ({@code
 *       PLUGIN_LOAD_FAILED}).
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
 *       org.openfitnessframework.off.core.definition.DefinitionPlugin} per definition and declares
 *       it in its manifest entry ({@code definitionPlugin}); the OFE has it run on the final report
 *       when the report is built (in the runner when one is used), not when the check runs.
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
