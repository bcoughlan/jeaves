package io.opentelemetry.javaagent.instrumentation.httpurlconnection;

import io.opentelemetry.instrumentation.api.internal.cache.Cache;
import io.opentelemetry.javaagent.bootstrap.CallDepth;
import io.opentelemetry.javaagent.bootstrap.jeaves.HttpMessage;
import io.opentelemetry.javaagent.bootstrap.jeaves.HttpStep;
import io.opentelemetry.javaagent.bootstrap.jeaves.Jeaves;
import io.opentelemetry.javaagent.bootstrap.jeaves.TeeInputStream;
import io.opentelemetry.javaagent.bootstrap.jeaves.TeeOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.util.List;
import java.util.Map;
import javax.annotation.Nullable;

/** Records {@link HttpURLConnection} calls for Jeaves. */
public final class JeavesHttpUrl {

  private static final Cache<HttpURLConnection, State> states = Cache.weak();

  private static final class State {
    final HttpStep step;
    @Nullable OutputStream rawOut;
    @Nullable OutputStream teeOut;
    @Nullable InputStream rawIn;
    @Nullable InputStream teeIn;
    boolean responseRecorded;

    State(HttpStep step) {
      this.step = step;
    }
  }

  /**
   * Called on entry to an instrumented method; returns true for the outermost call. Starts a step
   * for the connection the first time it is used.
   */
  public static boolean enter(HttpURLConnection connection) {
    CallDepth callDepth = CallDepth.forClass(JeavesHttpUrl.class);
    if (callDepth.getAndIncrement() > 0) {
      callDepth.decrementAndGet();
      return false;
    }
    if (states.get(connection) == null) {
      HttpStep step = Jeaves.startHttpStep();
      if (step != null) {
        recordRequest(step.request(), connection);
        states.put(connection, new State(step));
      }
    }
    return true;
  }

  public static void exit(
      HttpURLConnection connection,
      boolean responseAvailable,
      int responseCode,
      @Nullable Throwable throwable) {
    CallDepth callDepth = CallDepth.forClass(JeavesHttpUrl.class);
    // keep the depth > 0 while we inspect the connection: reading header fields can call
    // getInputStream() internally
    try {
      State state = states.get(connection);
      if (state == null) {
        return;
      }
      if (throwable != null && responseCode <= 0) {
        // no response (e.g. connection refused); don't touch the connection, reading header
        // fields would make it try to connect again
        state.step.response().setError(throwable);
      } else if (responseAvailable || throwable != null) {
        if (!recordResponse(state, connection) && throwable != null) {
          state.step.response().setError(throwable);
        }
      }
    } finally {
      callDepth.decrementAndGet();
    }
  }

  @Nullable
  public static OutputStream wrapOutputStream(
      HttpURLConnection connection, @Nullable OutputStream stream) {
    State state = states.get(connection);
    if (state == null || stream == null) {
      return stream;
    }
    synchronized (state) {
      if (state.rawOut == null) {
        state.rawOut = stream;
        state.teeOut = new TeeOutputStream(stream, state.step.request().body());
      }
      return state.rawOut == stream ? state.teeOut : stream;
    }
  }

  @Nullable
  public static InputStream wrapInputStream(
      HttpURLConnection connection, @Nullable InputStream stream) {
    State state = states.get(connection);
    if (state == null || stream == null) {
      return stream;
    }
    synchronized (state) {
      if (state.rawIn == null) {
        state.rawIn = stream;
        state.teeIn = new TeeInputStream(stream, state.step.response().body());
      }
      return state.rawIn == stream ? state.teeIn : stream;
    }
  }

  private static void recordRequest(HttpMessage message, HttpURLConnection connection) {
    message.setStartLine(connection.getRequestMethod() + " " + connection.getURL() + " HTTP/1.1");
    try {
      // only allowed before the connection is established
      for (Map.Entry<String, List<String>> entry :
          connection.getRequestProperties().entrySet()) {
        if (entry.getKey() == null) {
          continue;
        }
        for (String value : entry.getValue()) {
          message.addHeader(entry.getKey(), value);
        }
      }
    } catch (RuntimeException ignored) {
      // already connected
    }
  }

  private static boolean recordResponse(State state, HttpURLConnection connection) {
    synchronized (state) {
      if (state.responseRecorded) {
        return true;
      }
      String statusLine = connection.getHeaderField(0);
      if (statusLine == null) {
        return false;
      }
      HttpMessage message = state.step.response();
      message.setStartLine(statusLine);
      for (Map.Entry<String, List<String>> entry : connection.getHeaderFields().entrySet()) {
        if (entry.getKey() == null) {
          continue;
        }
        for (String value : entry.getValue()) {
          message.addHeader(entry.getKey(), value);
        }
      }
      state.responseRecorded = true;
      // the request method may have changed (e.g. GET to POST by getOutputStream)
      HttpMessage request = state.step.request();
      request.setStartLine(
          connection.getRequestMethod() + " " + connection.getURL() + " HTTP/1.1");
      return true;
    }
  }

  private JeavesHttpUrl() {}
}
