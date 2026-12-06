package io.opentelemetry.javaagent.bootstrap.jeaves;

import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import javax.annotation.Nullable;

/**
 * Configuration of the Jeaves recorder.
 *
 * <p>Every setting can be given as a system property ({@code -Dotel.instrumentation.jeaves.X=...})
 * or as an environment variable ({@code OTEL_INSTRUMENTATION_JEAVES_X=...}).
 */
public final class JeavesConfig {

  private static final String PREFIX = "otel.instrumentation.jeaves.";

  /** Recording is enabled when an output file is configured. */
  @Nullable static final String OUTPUT_FILE = get("output-file", null);

  static final boolean ENABLED = OUTPUT_FILE != null && !OUTPUT_FILE.trim().isEmpty();

  /** Append to an existing output file instead of truncating it on startup. */
  static final boolean APPEND = Boolean.parseBoolean(get("append", "false"));

  /** Maximum number of bytes (or chars) captured per HTTP body. */
  static final int MAX_BODY_SIZE = getInt("max-body-size", 1024 * 1024);

  /** Maximum number of rows captured per JDBC result set. */
  public static final int MAX_RESULT_SET_ROWS = getInt("max-result-set-rows", 1000);

  /** Whether JDBC result sets are captured. */
  public static final boolean CAPTURE_RESULT_SETS =
      Boolean.parseBoolean(get("capture-result-sets", "true"));

  /** Header names (case-insensitive) whose values are replaced with {@code <redacted>}. */
  static final Set<String> REDACTED_HEADERS =
      toSet(get("redacted-headers", "authorization,proxy-authorization,cookie,set-cookie"));

  /**
   * Header names (case-insensitive) left out of the recording. By default the context propagation
   * headers, which the agent itself adds to outbound requests.
   */
  static final Set<String> EXCLUDED_HEADERS =
      toSet(get("excluded-headers", "traceparent,tracestate,baggage"));

  /** Whether to record exchanges whose trace was not sampled by the OpenTelemetry sampler. */
  static final boolean RECORD_UNSAMPLED = Boolean.parseBoolean(get("record-unsampled", "false"));

  @Nullable
  static String get(String name, @Nullable String defaultValue) {
    String value = System.getProperty(PREFIX + name);
    if (value == null) {
      String env =
          (PREFIX + name).toUpperCase(Locale.ROOT).replace('.', '_').replace('-', '_');
      value = System.getenv(env);
    }
    return value != null ? value : defaultValue;
  }

  private static int getInt(String name, int defaultValue) {
    String value = get(name, null);
    if (value == null) {
      return defaultValue;
    }
    try {
      return Integer.parseInt(value.trim());
    } catch (NumberFormatException e) {
      return defaultValue;
    }
  }

  private static Set<String> toSet(@Nullable String value) {
    if (value == null || value.trim().isEmpty()) {
      return Collections.emptySet();
    }
    Set<String> result = new HashSet<>();
    for (String part : value.split(",")) {
      String trimmed = part.trim();
      if (!trimmed.isEmpty()) {
        result.add(trimmed.toLowerCase(Locale.ROOT));
      }
    }
    return Collections.unmodifiableSet(result);
  }

  private JeavesConfig() {}
}
