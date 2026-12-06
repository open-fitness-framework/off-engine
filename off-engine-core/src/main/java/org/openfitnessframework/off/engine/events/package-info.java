/**
 * The OFE's event catalogue (PROJ-15): every log line of the OFE is one {@link
 * org.openfitnessframework.off.engine.events.OfeEvent} with a stable name, a level and a fixed set
 * of fields; {@link org.openfitnessframework.off.engine.events.LogContext} carries the request id
 * and job id into every thread of a request or job; {@link
 * org.openfitnessframework.off.engine.events.EventListener}s (the metrics) see every event,
 * whatever the log level.
 */
@NullMarked
package org.openfitnessframework.off.engine.events;

import org.jspecify.annotations.NullMarked;
