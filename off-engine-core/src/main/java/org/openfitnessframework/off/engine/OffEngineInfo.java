package org.openfitnessframework.off.engine;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Properties;

/** Static facts about this OFF Engine build. */
public final class OffEngineInfo {

  /** The version of the OFF specification this engine implements. */
  public static final String SPEC_VERSION = "0.3-draft";

  /** The tool id of the OFE in {@code assessment.tools} (PROJ-7). */
  public static final String TOOL_ID = "https://open-fitness-framework.org/ofe";

  private static final String BUILD_RESOURCE = "ofe-build.properties";

  private static final String VERSION = loadVersion();

  private OffEngineInfo() {}

  /**
   * The version of this engine build, taken from the build.
   *
   * @return e.g. {@code 0.1.0-SNAPSHOT}
   */
  public static String version() {
    return VERSION;
  }

  private static String loadVersion() {
    try (InputStream in = OffEngineInfo.class.getResourceAsStream(BUILD_RESOURCE)) {
      if (in == null) {
        throw new IllegalStateException("resource " + BUILD_RESOURCE + " is missing");
      }
      Properties properties = new Properties();
      properties.load(in);
      String version = properties.getProperty("version", "").strip();
      if (version.isEmpty() || version.startsWith("${")) {
        throw new IllegalStateException("the engine version was not filled in by the build");
      }
      return version;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
