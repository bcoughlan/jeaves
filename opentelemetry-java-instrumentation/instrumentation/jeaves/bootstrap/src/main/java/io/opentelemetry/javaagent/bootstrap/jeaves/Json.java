package io.opentelemetry.javaagent.bootstrap.jeaves;

import java.util.List;
import java.util.Locale;
import javax.annotation.Nullable;

/** Minimal JSON rendering of parameter lists and rows. */
final class Json {

  static void append(StringBuilder sb, @Nullable Object value) {
    if (value == null) {
      sb.append("null");
    } else if (value instanceof Boolean) {
      sb.append(value);
    } else if (value instanceof Number) {
      String s = value.toString();
      if (isJsonNumber(s)) {
        sb.append(s);
      } else {
        appendString(sb, s);
      }
    } else if (value instanceof List) {
      sb.append('[');
      boolean first = true;
      for (Object item : (List<?>) value) {
        if (!first) {
          sb.append(", ");
        }
        first = false;
        append(sb, item);
      }
      sb.append(']');
    } else {
      appendString(sb, value.toString());
    }
  }

  private static boolean isJsonNumber(String s) {
    return !s.isEmpty() && s.matches("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?");
  }

  private static void appendString(StringBuilder sb, String s) {
    sb.append('"');
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      switch (c) {
        case '"':
          sb.append("\\\"");
          break;
        case '\\':
          sb.append("\\\\");
          break;
        case '\n':
          sb.append("\\n");
          break;
        case '\r':
          sb.append("\\r");
          break;
        case '\t':
          sb.append("\\t");
          break;
        default:
          if (c < 0x20) {
            sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
          } else {
            sb.append(c);
          }
      }
    }
    sb.append('"');
  }

  private Json() {}
}
