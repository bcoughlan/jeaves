package io.opentelemetry.javaagent.bootstrap.jeaves;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.annotation.Nullable;

/** An HTTP request or response: start line, headers and body. */
public final class HttpMessage {

  @Nullable private volatile String startLine;
  private final List<String[]> headers = new ArrayList<>();
  private final BodyCapture body = new BodyCapture();
  @Nullable private volatile String error;

  HttpMessage() {}

  /**
   * Sets the first line, e.g. {@code GET /orders?id=1 HTTP/1.1} or {@code HTTP/1.1 200 OK}.
   */
  public void setStartLine(String startLine) {
    this.startLine = startLine;
  }

  public void addHeader(@Nullable String name, @Nullable String value) {
    if (name == null) {
      return;
    }
    synchronized (headers) {
      headers.add(new String[] {name, value == null ? "" : value});
    }
  }

  /** Removes all headers, e.g. before re-reading the final set of headers of a response. */
  public void clearHeaders() {
    synchronized (headers) {
      headers.clear();
    }
  }

  public boolean hasHeaders() {
    synchronized (headers) {
      return !headers.isEmpty();
    }
  }

  public BodyCapture body() {
    return body;
  }

  /** Records that the request failed, e.g. with a connection error, instead of a response. */
  public void setError(@Nullable Throwable throwable) {
    if (throwable != null) {
      this.error = throwable.getClass().getName() + ": " + throwable.getMessage();
    }
  }

  @Nullable
  String getHeader(String name) {
    synchronized (headers) {
      for (String[] header : headers) {
        if (header[0].equalsIgnoreCase(name)) {
          return header[1];
        }
      }
    }
    return null;
  }

  String render() {
    StringBuilder sb = new StringBuilder();
    String line = startLine;
    if (line != null) {
      sb.append(line).append('\n');
    }
    synchronized (headers) {
      for (String[] header : headers) {
        String lowerCaseName = header[0].toLowerCase(Locale.ROOT);
        if (JeavesConfig.EXCLUDED_HEADERS.contains(lowerCaseName)) {
          continue;
        }
        sb.append(header[0]).append(": ");
        if (JeavesConfig.REDACTED_HEADERS.contains(lowerCaseName)) {
          sb.append("<redacted>");
        } else {
          sb.append(header[1]);
        }
        sb.append('\n');
      }
    }
    String renderedBody = body.render(getHeader("Content-Type"));
    if (!renderedBody.isEmpty()) {
      sb.append('\n').append(renderedBody);
    }
    String err = error;
    if (err != null) {
      if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') {
        sb.append('\n');
      }
      sb.append("error: ").append(err);
    }
    // drop a single trailing newline coming from the header block
    if (sb.length() > 0 && sb.charAt(sb.length() - 1) == '\n' && renderedBody.isEmpty()) {
      sb.setLength(sb.length() - 1);
    }
    return sb.toString();
  }
}
