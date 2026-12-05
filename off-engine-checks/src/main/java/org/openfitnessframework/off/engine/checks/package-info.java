/**
 * The OFE's built-in checks (PROJ-9): schema conformity and attribute completeness, with their
 * published {@code AssertionDefinition} documents and their limitation codes.
 *
 * <p>Both checks read a single-file snapshot as CSV or GeoPackage, detected from the content. They
 * use neither the network nor processes (enforced by forbidden-apis), and their evidence never
 * contains attribute values.
 *
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §7</a>
 */
@NullMarked
package org.openfitnessframework.off.engine.checks;

import org.jspecify.annotations.NullMarked;
