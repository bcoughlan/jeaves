package io.opentelemetry.javaagent.bootstrap.jeaves;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.annotation.Nullable;

/**
 * One recorded inbound HTTP request: the request, the response and the steps (outbound HTTP calls
 * and database calls) performed while handling it.
 */
public final class Exchange {

  private final HttpMessage request = new HttpMessage();
  private final HttpMessage response = new HttpMessage();
  private final List<Step> steps = new ArrayList<>();
  private final AtomicBoolean finished = new AtomicBoolean();
  private volatile boolean async;
  @Nullable private volatile Object servletResponse;

  // the first stream/reader/writer the application obtained for each body is the one captured
  @Nullable private Object requestStream;
  @Nullable private BufferedReader requestReader;
  @Nullable private BufferedReader requestReaderTee;
  @Nullable private Object responseStream;
  @Nullable private PrintWriter responseWriter;
  @Nullable private PrintWriter responseWriterTee;

  Exchange() {}

  public HttpMessage request() {
    return request;
  }

  public HttpMessage response() {
    return response;
  }

  public boolean isFinished() {
    return finished.get();
  }

  public HttpStep newHttpStep() {
    HttpStep step = new HttpStep();
    addStep(step);
    return step;
  }

  public DbStep newDbStep() {
    DbStep step = new DbStep();
    addStep(step);
    return step;
  }

  private void addStep(Step step) {
    synchronized (steps) {
      steps.add(step);
    }
  }

  public void setAsync() {
    async = true;
  }

  public boolean isAsync() {
    return async;
  }

  public void setServletResponse(@Nullable Object response) {
    if (response != null && servletResponse == null) {
      servletResponse = response;
    }
  }

  @Nullable
  public Object getServletResponse() {
    return servletResponse;
  }

  /** Captures what the application reads from the given request body input stream. */
  public synchronized void registerRequestStream(@Nullable Object stream) {
    if (stream != null && requestStream == null && !finished.get()) {
      requestStream = stream;
      Jeaves.registerStream(stream, request.body());
    }
  }

  /** Captures what the application writes to the given response body output stream. */
  public synchronized void registerResponseStream(@Nullable Object stream) {
    if (stream != null && responseStream == null && !finished.get()) {
      responseStream = stream;
      Jeaves.registerStream(stream, response.body());
    }
  }

  /** Returns a reader that captures what the application reads from the request body. */
  public synchronized BufferedReader wrapRequestReader(BufferedReader reader) {
    if (reader instanceof TeeBufferedReader || finished.get()) {
      return reader;
    }
    if (requestReader == null) {
      requestReader = reader;
      requestReaderTee = new TeeBufferedReader(reader, request.body());
    }
    return requestReader == reader && requestReaderTee != null ? requestReaderTee : reader;
  }

  /** Returns a writer that captures what the application writes to the response body. */
  public synchronized PrintWriter wrapResponseWriter(PrintWriter writer) {
    if (writer instanceof TeePrintWriter || finished.get()) {
      return writer;
    }
    if (responseWriter == null) {
      responseWriter = writer;
      responseWriterTee = new TeePrintWriter(writer, response.body());
    }
    return responseWriter == writer && responseWriterTee != null ? responseWriterTee : writer;
  }

  /** Writes the exchange to the recording. Only the first call has an effect. */
  public void finish() {
    if (!finished.compareAndSet(false, true)) {
      return;
    }
    synchronized (this) {
      if (requestStream != null) {
        Jeaves.unregisterStream(requestStream);
      }
      if (responseStream != null) {
        Jeaves.unregisterStream(responseStream);
      }
      servletResponse = null;
    }
    List<Step> snapshot;
    synchronized (steps) {
      snapshot = new ArrayList<>(steps);
    }
    StringBuilder sb = new StringBuilder();
    Yaml.appendField(sb, "- ", "request", request.render());
    Yaml.appendField(sb, "  ", "response", response.render());
    if (snapshot.isEmpty()) {
      sb.append("  steps: []\n");
    } else {
      sb.append("  steps:\n");
      for (Step step : snapshot) {
        Yaml.appendField(sb, "    - ", "type", step.type());
        Yaml.appendField(sb, "      ", "request", step.renderRequest());
        Yaml.appendField(sb, "      ", "response", step.renderResponse());
      }
    }
    JeavesOutput.write(sb.toString());
  }
}
