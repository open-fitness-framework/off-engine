/**
 * Snapshot downloads under network controls (PROJ-12): the settings (limits, time limits,
 * parallelism, allowlist, extra CA) and the name lookup. The downloads themselves run inside {@link
 * org.openfitnessframework.off.engine.OffEngine#assess}, so that every adapter applies the same
 * controls.
 *
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §4.3, §13</a>
 */
@NullMarked
package org.openfitnessframework.off.engine.download;

import org.jspecify.annotations.NullMarked;
