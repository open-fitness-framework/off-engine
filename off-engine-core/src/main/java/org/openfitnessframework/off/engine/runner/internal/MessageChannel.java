package org.openfitnessframework.off.engine.runner.internal;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.util.concurrent.locks.ReentrantLock;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.JsonLimits;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.engine.runner.RunnerProtocol;

/**
 * One connection of the runner protocol: JSON objects, one per line, at most {@value
 * RunnerProtocol#MAX_MESSAGE_BYTES} bytes each. Reading happens on one thread; sending is safe from
 * several threads.
 */
public final class MessageChannel implements AutoCloseable {

  /** Parser limits of a message: the document limit of the protocol, a little more nesting. */
  static final JsonLimits LIMITS =
      JsonLimits.DEFAULTS
          .withMaxDocumentBytes(RunnerProtocol.MAX_MESSAGE_BYTES)
          .withMaxDepth(JsonLimits.DEFAULTS.maxDepth() + 8);

  private final SocketChannel channel;
  private final InputStream in;
  private final OutputStream out;
  private final ReentrantLock sending = new ReentrantLock();

  /**
   * Wraps a connected channel.
   *
   * @param channel the channel
   */
  public MessageChannel(SocketChannel channel) {
    this.channel = channel;
    this.in = new BufferedInputStream(Channels.newInputStream(channel), 64 * 1024);
    this.out = Channels.newOutputStream(channel);
  }

  /**
   * The channel.
   *
   * @return the channel
   */
  public SocketChannel channel() {
    return channel;
  }

  /**
   * Reads the next message.
   *
   * @return the message, a JSON object
   * @throws EOFException if the other side closed the connection
   * @throws ProtocolException if the message is too large, not JSON or not an object
   * @throws IOException if reading fails
   */
  public JsonObject read() throws IOException {
    ByteArrayOutputStream line = new ByteArrayOutputStream();
    while (true) {
      int b = in.read();
      if (b == -1) {
        throw new EOFException("the connection was closed");
      }
      if (b == '\n') {
        break;
      }
      if (line.size() >= RunnerProtocol.MAX_MESSAGE_BYTES) {
        throw new ProtocolException("message larger than 16 MiB");
      }
      line.write(b);
    }
    Validation<JsonValue> parsed = OffJson.parse(line.toByteArray(), LIMITS);
    if (!parsed.isValid()) {
      throw new ProtocolException("message is not valid JSON");
    }
    if (!(parsed.value() instanceof JsonObject object)) {
      throw new ProtocolException("message is not a JSON object");
    }
    return object;
  }

  /**
   * Sends a message.
   *
   * @param message the message
   * @throws ProtocolException if the message is larger than the protocol allows
   * @throws IOException if writing fails
   */
  public void send(JsonObject message) throws IOException {
    Validation<byte[]> bytes = Jcs.write(message);
    if (!bytes.isValid()) {
      throw new ProtocolException("message cannot be written as JSON");
    }
    if (bytes.value().length > RunnerProtocol.MAX_MESSAGE_BYTES) {
      throw new ProtocolException("message larger than 16 MiB");
    }
    sending.lock();
    try {
      out.write(bytes.value());
      out.write('\n');
      out.flush();
    } finally {
      sending.unlock();
    }
  }

  /** Closes the connection; the reading thread then ends with an exception. */
  @Override
  public void close() {
    try {
      channel.close();
    } catch (IOException e) {
      // already closed
    }
  }

  /** A message that breaks the protocol (EC-5). */
  public static final class ProtocolException extends IOException {
    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what is wrong, without message contents
     */
    public ProtocolException(String message) {
      super(message);
    }
  }
}
