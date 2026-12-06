package org.openfitnessframework.off.engine.server.internal;

import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

/**
 * Where jobs are kept. The service keeps them in memory only ({@link InMemoryJobStore}); after a
 * restart every earlier job is gone. Callers synchronise access.
 */
public interface JobStore {

  /**
   * Adds a job.
   *
   * @param job the job
   */
  void add(Job job);

  /**
   * Finds a job.
   *
   * @param id the id
   * @return the job
   */
  Optional<Job> find(UUID id);

  /**
   * Removes a job.
   *
   * @param id the id
   */
  void remove(UUID id);

  /**
   * Every job.
   *
   * @return the jobs
   */
  Collection<Job> all();
}
