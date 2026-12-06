package org.openfitnessframework.off.engine.events;

import java.util.Map;

/** Sees every catalogue event, whatever the log level (the metrics, PROJ-15 AC-12). */
@FunctionalInterface
public interface EventListener {

  /**
   * Called on the thread that wrote the event; must be fast and must not throw.
   *
   * @param event the event
   * @param fields its fields: {@link String}, {@link Long}, {@link Boolean} or a list of strings
   */
  void onEvent(OfeEvent event, Map<String, Object> fields);
}
