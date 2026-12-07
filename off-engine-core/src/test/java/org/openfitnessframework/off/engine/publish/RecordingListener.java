package org.openfitnessframework.off.engine.publish;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.openfitnessframework.off.engine.events.EventListener;
import org.openfitnessframework.off.engine.events.OfeEvent;

/** Records catalogue events for assertions. */
public final class RecordingListener implements EventListener {

  /** One recorded event. */
  public record Seen(String name, Map<String, Object> fields) {}

  private final List<Seen> seen = new CopyOnWriteArrayList<>();

  @Override
  public void onEvent(OfeEvent event, Map<String, Object> fields) {
    seen.add(new Seen(event.eventName(), Map.copyOf(fields)));
  }

  /**
   * The names in order.
   *
   * @return the names
   */
  public List<String> names() {
    return seen.stream().map(Seen::name).toList();
  }

  /**
   * The fields of the last event with this name.
   *
   * @param name the event name
   * @return its fields
   */
  public Map<String, Object> last(String name) {
    for (int i = seen.size() - 1; i >= 0; i--) {
      if (seen.get(i).name().equals(name)) {
        return seen.get(i).fields();
      }
    }
    throw new AssertionError("no event " + name + " in " + names());
  }

  /**
   * How often an event was seen.
   *
   * @param name the event name
   * @return the count
   */
  public long count(String name) {
    return seen.stream().filter(s -> s.name().equals(name)).count();
  }

  /**
   * Every event seen, in order.
   *
   * @return a copy
   */
  public List<Seen> seen() {
    return List.copyOf(seen);
  }
}
