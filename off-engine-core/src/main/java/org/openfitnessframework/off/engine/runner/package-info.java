/**
 * The check runner: a separate process without network access that executes check code for the HTTP
 * service and talks to it over a Unix socket on the shared job volume.
 *
 * <p>This package currently holds only a skeleton: the runner listens on its socket and answers a
 * {@code ping}. The runner protocol follows with PROJ-14.
 */
@NullMarked
package org.openfitnessframework.off.engine.runner;

import org.jspecify.annotations.NullMarked;
