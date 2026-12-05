package org.openfitnessframework.off.engine.runner;

import java.io.BufferedReader;
import java.io.IOException;

/**
 * Constants of the preliminary runner protocol: one request line, one response line.
 *
 * <p>Only the liveness ping exists until PROJ-14 defines the versioned runner protocol.
 */
public final class RunnerProtocol {

  /** File name of the runner's Unix socket in the job directory. */
  public static final String SOCKET_FILE_NAME = "runner.sock";

  /** Request line asking whether the runner is alive. */
  public static final String PING = "ping";

  /** Response line to {@link #PING}. */
  public static final String PONG = "pong";

  /** Response line to any request the runner does not know. */
  public static final String UNKNOWN_REQUEST = "error unknown-request";

  /** Longest request line that is read; longer input is cut off and treated as unknown. */
  static final int MAX_LINE_LENGTH = 256;

  private RunnerProtocol() {}

  /**
   * Reads one line of at most {@link #MAX_LINE_LENGTH} characters, without the line break.
   *
   * @return the line, or an empty string if the stream ended first
   */
  static String readLine(BufferedReader in) throws IOException {
    StringBuilder line = new StringBuilder();
    int c;
    while ((c = in.read()) != -1 && c != '\n') {
      if (line.length() >= MAX_LINE_LENGTH) {
        return UNKNOWN_REQUEST;
      }
      line.append((char) c);
    }
    return line.toString();
  }
}
