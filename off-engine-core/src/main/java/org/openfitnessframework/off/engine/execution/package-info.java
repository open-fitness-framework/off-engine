/**
 * The execution API: turns statements into validated records, one per statement, and replaces every
 * failing, hanging, invalid or missing check with an inconclusive record (PROJ-6).
 *
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §6.3, §6.4</a>
 */
@NullMarked
package org.openfitnessframework.off.engine.execution;

import org.jspecify.annotations.NullMarked;
