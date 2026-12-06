package io.opentelemetry.javaagent.bootstrap.jeaves;

import java.util.Locale;

/** Minimal YAML emitter for the recording format. */
final class Yaml {

  /**
   * Appends {@code key: value} where the value is rendered as a literal block scalar when it spans
   * multiple lines, and as a double quoted scalar otherwise.
   *
   * @param prefix text written before the key: its indentation, e.g. {@code "  "} or {@code "- "}
   */
  static void appendField(StringBuilder sb, String prefix, String key, String value) {
    sb.append(prefix).append(key).append(':');
    if (value.indexOf('\n') >= 0 && isBlockSafe(value)) {
      appendBlock(sb, prefix.length() + 2, value);
    } else if (isPlain(value)) {
      sb.append(' ').append(value).append('\n');
    } else {
      sb.append(' ');
      appendQuoted(sb, value);
      sb.append('\n');
    }
  }

  /** Simple lower case words (e.g. step types) are written without quotes. */
  private static boolean isPlain(String value) {
    if (value.isEmpty() || value.length() > 20) {
      return false;
    }
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      if (c < 'a' || c > 'z') {
        return false;
      }
    }
    switch (value) {
      case "true":
      case "false":
      case "null":
      case "yes":
      case "no":
      case "on":
      case "off":
      case "y":
      case "n":
        return false;
      default:
        return true;
    }
  }

  static String spaces(int n) {
    StringBuilder sb = new StringBuilder(n);
    for (int i = 0; i < n; i++) {
      sb.append(' ');
    }
    return sb.toString();
  }

  private static void appendBlock(StringBuilder sb, int indent, String value) {
    int trailingNewlines = 0;
    for (int i = value.length() - 1; i >= 0 && value.charAt(i) == '\n'; i--) {
      trailingNewlines++;
    }
    String content = value.substring(0, value.length() - trailingNewlines);
    sb.append(" |");
    // an explicit indentation indicator is needed when the first line starts with a space
    if (content.startsWith(" ") || content.startsWith("\n")) {
      sb.append('2');
    }
    if (trailingNewlines == 0) {
      sb.append('-');
    } else if (trailingNewlines > 1) {
      sb.append('+');
    }
    sb.append('\n');
    String pad = spaces(indent);
    String[] lines = content.split("\n", -1);
    for (String line : lines) {
      if (!line.isEmpty()) {
        sb.append(pad).append(line);
      }
      sb.append('\n');
    }
    for (int i = 1; i < trailingNewlines; i++) {
      sb.append('\n');
    }
  }

  /** Literal blocks can only contain printable characters; CR and the BOM are not preserved. */
  private static boolean isBlockSafe(String value) {
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      if (c == '\n' || c == '\t') {
        continue;
      }
      if (c < 0x20 || c == 0x7F || (c >= 0x80 && c < 0xA0) || c == '﻿' || c == '￾'
          || c == '￿') {
        return false;
      }
      if (Character.isHighSurrogate(c)) {
        if (i + 1 >= value.length() || !Character.isLowSurrogate(value.charAt(i + 1))) {
          return false;
        }
        i++;
      } else if (Character.isLowSurrogate(c)) {
        return false;
      }
    }
    // a line consisting only of whitespace after content is fine, but a last line of spaces
    // would be treated as trailing whitespace; be conservative and quote such values
    return !value.endsWith(" ");
  }

  private static void appendQuoted(StringBuilder sb, String value) {
    sb.append('"');
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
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
          if (c < 0x20 || c == 0x7F || (c >= 0x80 && c < 0xA0) || c == '﻿'
              || (Character.isSurrogate(c) && !validSurrogate(value, i))) {
            sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
          } else {
            sb.append(c);
          }
      }
    }
    sb.append('"');
  }

  private static boolean validSurrogate(String value, int i) {
    char c = value.charAt(i);
    if (Character.isHighSurrogate(c)) {
      return i + 1 < value.length() && Character.isLowSurrogate(value.charAt(i + 1));
    }
    return i > 0 && Character.isHighSurrogate(value.charAt(i - 1));
  }

  private Yaml() {}
}
