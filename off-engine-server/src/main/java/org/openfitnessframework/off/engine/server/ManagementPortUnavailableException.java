package org.openfitnessframework.off.engine.server;

/**
 * The management port for {@code /metrics} cannot be bound, e.g. because it is in use (PROJ-15
 * EC-4). Nothing of the service has been started.
 */
public final class ManagementPortUnavailableException extends IllegalStateException {

  private static final long serialVersionUID = 1L;

  /**
   * Creates the exception.
   *
   * @param message what happened and what to do, without secrets
   * @param cause the bind failure
   */
  public ManagementPortUnavailableException(String message, Throwable cause) {
    super(message, cause);
  }
}
