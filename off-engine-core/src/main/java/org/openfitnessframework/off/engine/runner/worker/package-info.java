/**
 * Fresh check workers per job (PROJ-20): the check runner runs every Java check of a job in worker
 * processes, one per source (the built-in checks, each plug-in JAR), started for that job only and
 * gone before the next one; at startup, short-lived verification workers compare each plug-in JAR's
 * classes with its manifest. The worker protocol between runner and worker is internal and not
 * versioned publicly.
 */
@NullMarked
package org.openfitnessframework.off.engine.runner.worker;

import org.jspecify.annotations.NullMarked;
