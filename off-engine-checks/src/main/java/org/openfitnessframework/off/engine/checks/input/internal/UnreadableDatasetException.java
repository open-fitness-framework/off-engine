package org.openfitnessframework.off.engine.checks.input.internal;

/**
 * The file was detected as CSV or GeoPackage but cannot be read as one. The message names the cause
 * in general terms only: never a file path, a value or a library message.
 */
public final class UnreadableDatasetException extends Exception {

  private static final long serialVersionUID = 1L;

  /**
   * Creates the exception.
   *
   * @param message a short English cause without values or paths
   */
  public UnreadableDatasetException(String message) {
    super(message, null, false, false);
  }
}
