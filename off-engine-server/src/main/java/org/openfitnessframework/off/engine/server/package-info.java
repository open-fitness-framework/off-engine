/**
 * HTTP adapter of the OFF Engine (OFE). It translates between HTTP and the engine API and contains
 * no engine logic of its own.
 *
 * <p>The HTTP API is described by the hand-written OpenAPI 3.1 document {@code
 * openapi/openapi.yaml}, served at {@code /openapi.json}. An endpoint that is not in the document
 * does not exist.
 */
@NullMarked
package org.openfitnessframework.off.engine.server;

import org.jspecify.annotations.NullMarked;
