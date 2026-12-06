package io.opentelemetry.javaagent.bootstrap.jeaves;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;
import javax.annotation.Nullable;

/**
 * Collects (a bounded prefix of) an HTTP body as it streams through the application, either as
 * bytes or as characters.
 */
public final class BodyCapture {

  private static final int LIMIT = JeavesConfig.MAX_BODY_SIZE;
  @Nullable private ByteArrayOutputStream bytes;
  @Nullable private StringBuilder chars;
  private long total;

  BodyCapture() {}

  public synchronized void write(int b) {
    total++;
    ByteArrayOutputStream out = bytes();
    if (out.size() < LIMIT) {
      out.write(b);
    }
  }

  public synchronized void write(@Nullable byte[] b, int off, int len) {
    if (b == null || len <= 0 || off < 0 || off + len > b.length) {
      return;
    }
    total += len;
    ByteArrayOutputStream out = bytes();
    int room = LIMIT - out.size();
    if (room > 0) {
      out.write(b, off, Math.min(room, len));
    }
  }

  public void write(@Nullable byte[] b) {
    if (b != null) {
      write(b, 0, b.length);
    }
  }

  public synchronized void write(@Nullable ByteBuffer buffer) {
    if (buffer == null) {
      return;
    }
    ByteBuffer copy = buffer.duplicate();
    int len = copy.remaining();
    total += len;
    ByteArrayOutputStream out = bytes();
    int room = LIMIT - out.size();
    if (room > 0) {
      byte[] tmp = new byte[Math.min(room, len)];
      copy.get(tmp);
      out.write(tmp, 0, tmp.length);
    }
  }

  public synchronized void writeChar(int c) {
    total++;
    StringBuilder sb = chars();
    if (sb.length() < LIMIT) {
      sb.append((char) c);
    }
  }

  public synchronized void writeChars(@Nullable char[] c, int off, int len) {
    if (c == null || len <= 0 || off < 0 || off + len > c.length) {
      return;
    }
    total += len;
    StringBuilder sb = chars();
    int room = LIMIT - sb.length();
    if (room > 0) {
      sb.append(c, off, Math.min(room, len));
    }
  }

  public synchronized void writeChars(@Nullable CharSequence s, int off, int len) {
    if (s == null || len <= 0 || off < 0 || off + len > s.length()) {
      return;
    }
    total += len;
    StringBuilder sb = chars();
    int room = LIMIT - sb.length();
    if (room > 0) {
      sb.append(s, off, off + Math.min(room, len));
    }
  }

  /** Replaces whatever was captured with the given complete text body. */
  public synchronized void setText(@Nullable String text) {
    bytes = null;
    chars = null;
    total = 0;
    if (text != null) {
      writeChars(text, 0, text.length());
    }
  }

  public synchronized boolean isEmpty() {
    return total == 0;
  }

  private ByteArrayOutputStream bytes() {
    if (bytes == null) {
      bytes = new ByteArrayOutputStream();
    }
    return bytes;
  }

  private StringBuilder chars() {
    if (chars == null) {
      chars = new StringBuilder();
    }
    return chars;
  }

  synchronized String render(@Nullable String contentType) {
    if (total == 0) {
      return "";
    }
    StringBuilder result = new StringBuilder();
    long captured = 0;
    if (chars != null && chars.length() > 0) {
      result.append(chars);
      captured += chars.length();
    }
    if (bytes != null && bytes.size() > 0) {
      byte[] data = bytes.toByteArray();
      captured += data.length;
      String text = decode(data, charset(contentType));
      if (text == null || looksBinary(text)) {
        String encoded = Base64.getMimeEncoder(76, new byte[] {'\n'}).encodeToString(data);
        result.append("<binary body, base64>\n").append(encoded);
      } else {
        result.append(text);
      }
    }
    if (total > captured) {
      if (result.length() > 0 && result.charAt(result.length() - 1) != '\n') {
        result.append('\n');
      }
      result.append("<truncated: captured ").append(captured).append(" of ").append(total);
      result.append(">");
    }
    return result.toString();
  }

  private static Charset charset(@Nullable String contentType) {
    if (contentType != null) {
      for (String part : contentType.split(";")) {
        String trimmed = part.trim();
        if (trimmed.toLowerCase(Locale.ROOT).startsWith("charset=")) {
          String name = trimmed.substring("charset=".length()).replace("\"", "").trim();
          try {
            return Charset.forName(name);
          } catch (RuntimeException e) {
            // fall through to the default
          }
        }
      }
    }
    return StandardCharsets.UTF_8;
  }

  @Nullable
  private static String decode(byte[] data, Charset charset) {
    CharsetDecoder decoder =
        charset
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
    try {
      CharBuffer decoded = decoder.decode(ByteBuffer.wrap(data));
      return decoded.toString();
    } catch (CharacterCodingException e) {
      // the body may have been truncated in the middle of a multi byte character
      try {
        return new String(data, charset);
      } catch (RuntimeException ignored) {
        return null;
      }
    }
  }

  private static boolean looksBinary(String text) {
    int suspicious = 0;
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (c == '�' || (c < 0x20 && c != '\n' && c != '\r' && c != '\t')) {
        suspicious++;
      }
    }
    return text.indexOf('\0') >= 0 || suspicious * 100 > text.length();
  }
}
