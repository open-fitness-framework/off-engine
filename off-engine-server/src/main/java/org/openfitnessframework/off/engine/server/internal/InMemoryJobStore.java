package org.openfitnessframework.off.engine.server.internal;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Jobs in memory. */
public final class InMemoryJobStore implements JobStore {

  private final Map<UUID, Job> jobs = new ConcurrentHashMap<>();

  /** Creates an empty store. */
  public InMemoryJobStore() {}

  @Override
  public void add(Job job) {
    jobs.put(job.id(), job);
  }

  @Override
  public Optional<Job> find(UUID id) {
    return Optional.ofNullable(jobs.get(id));
  }

  @Override
  public void remove(UUID id) {
    jobs.remove(id);
  }

  @Override
  public Collection<Job> all() {
    return List.copyOf(jobs.values());
  }
}
