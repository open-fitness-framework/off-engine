package org.openfitnessframework.off.engine.download.internal;

import java.io.EOFException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.jspecify.annotations.Nullable;

/** The input streams of the HTTP client: timed socket reads, length-bounded and chunked bodies. */
public final class HttpStreams {

  private HttpStreams() {}

  /** No data arrived within the idle timeout. */
  public static final class IdleTimeout extends SocketTimeoutException {
    private static final long serialVersionUID = 1L;

    IdleTimeout() {
      super("idle timeout");
    }
  }

  /** The time limit of the order passed during a read. */
  public static final class DeadlineExceeded extends IOException {
    private static final long serialVersionUID = 1L;

    DeadlineExceeded() {
      super("time limit of the order");
    }
  }

  /**
   * Reads from a socket with the idle timeout, but never past the deadline: before every read the
   * socket timeout is set to the smaller of both.
   */
  public static final class TimedInputStream extends FilterInputStream {
    private final Socket socket;
    private final Duration idle;
    private final Deadline deadline;

    /**
     * Wraps the input of a socket.
     *
     * @param socket the socket
     * @param in its input stream
     * @param idle the idle timeout
     * @param deadline the deadline of the order
     */
    public TimedInputStream(Socket socket, InputStream in, Duration idle, Deadline deadline) {
      super(in);
      this.socket = socket;
      this.idle = idle;
      this.deadline = deadline;
    }

    @Override
    public int read() throws IOException {
      byte[] one = new byte[1];
      int n = read(one, 0, 1);
      return n < 0 ? -1 : one[0] & 0xff;
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
      if (deadline.passed()) {
        throw new DeadlineExceeded();
      }
      boolean deadlineBound = deadline.bounds(idle);
      socket.setSoTimeout(deadline.timeoutMillis(idle));
      try {
        return super.read(b, off, len);
      } catch (SocketTimeoutException e) {
        if (deadlineBound || deadline.passed()) {
          throw new DeadlineExceeded();
        }
        throw new IdleTimeout();
      }
    }
  }

  /** Exactly {@code length} bytes of the underlying stream; an early end is an error. */
  public static final class LengthInputStream extends FilterInputStream {
    private long remaining;

    /**
     * Bounds a stream.
     *
     * @param in the stream
     * @param length the number of bytes
     */
    public LengthInputStream(InputStream in, long length) {
      super(in);
      this.remaining = length;
    }

    @Override
    public int read() throws IOException {
      byte[] one = new byte[1];
      int n = read(one, 0, 1);
      return n < 0 ? -1 : one[0] & 0xff;
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
      if (remaining <= 0) {
        return -1;
      }
      int n = super.read(b, off, (int) Math.min(len, remaining));
      if (n < 0) {
        throw new EOFException("the body ended before Content-Length");
      }
      remaining -= n;
      return n;
    }
  }

  /** Decodes {@code Transfer-Encoding: chunked} (RFC 9112 §7.1); trailers are skipped. */
  public static final class ChunkedInputStream extends FilterInputStream {
    private static final int MAX_LINE = 4096;
    private long remaining;
    private boolean done;

    /**
     * Decodes a chunked body.
     *
     * @param in the stream after the response head
     */
    public ChunkedInputStream(InputStream in) {
      super(in);
    }

    @Override
    public int read() throws IOException {
      byte[] one = new byte[1];
      int n = read(one, 0, 1);
      return n < 0 ? -1 : one[0] & 0xff;
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
      if (done) {
        return -1;
      }
      if (remaining == 0) {
        remaining = nextChunkSize();
        if (remaining == 0) {
          while (!readLine(in).isEmpty()) {
            // trailer field, ignored
          }
          done = true;
          return -1;
        }
      }
      int n = in.read(b, off, (int) Math.min(len, remaining));
      if (n < 0) {
        throw new EOFException("the chunked body ended early");
      }
      remaining -= n;
      if (remaining == 0 && !readLine(in).isEmpty()) {
        throw new IOException("malformed chunk");
      }
      return n;
    }

    private long nextChunkSize() throws IOException {
      String line = readLine(in);
      int semicolon = line.indexOf(';');
      String hex = (semicolon >= 0 ? line.substring(0, semicolon) : line).strip();
      if (hex.isEmpty() || hex.length() > 15) {
        throw new IOException("malformed chunk size");
      }
      try {
        long size = Long.parseLong(hex, 16);
        if (size < 0) {
          throw new IOException("malformed chunk size");
        }
        return size;
      } catch (NumberFormatException e) {
        throw new IOException("malformed chunk size", e);
      }
    }
  }

  /**
   * Reads one line ending in CRLF (or LF) as ISO-8859-1, at most 4096 bytes.
   *
   * @param in the stream
   * @return the line without the line end
   * @throws IOException on an early end or a line that is too long
   */
  public static String readLine(InputStream in) throws IOException {
    return readLine(in, ChunkedInputStream.MAX_LINE, null);
  }

  /**
   * Reads one line ending in CRLF (or LF) as ISO-8859-1.
   *
   * @param in the stream
   * @param max the largest number of bytes
   * @param budget the remaining bytes of the response head, decremented, or {@code null}
   * @return the line without the line end
   * @throws IOException on an early end or a line that is too long
   */
  public static String readLine(InputStream in, int max, int @Nullable [] budget)
      throws IOException {
    StringBuilder line = new StringBuilder();
    while (true) {
      int c = in.read();
      if (c < 0) {
        throw new EOFException("the response ended early");
      }
      if (budget != null && --budget[0] < 0) {
        throw new IOException("the response head is too large");
      }
      if (c == '\n') {
        int length = line.length();
        if (length > 0 && line.charAt(length - 1) == '\r') {
          line.setLength(length - 1);
        }
        return line.toString();
      }
      if (line.length() >= max) {
        throw new IOException("a line of the response is too long");
      }
      line.append((char) c);
    }
  }

  /**
   * The bytes of a request head.
   *
   * @param text the head
   * @return its US-ASCII bytes
   */
  static byte[] ascii(String text) {
    return text.getBytes(StandardCharsets.US_ASCII);
  }
}
