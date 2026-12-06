package io.opentelemetry.javaagent.instrumentation.okhttp.v3_0;

import io.opentelemetry.javaagent.bootstrap.jeaves.HttpMessage;
import io.opentelemetry.javaagent.bootstrap.jeaves.HttpStep;
import io.opentelemetry.javaagent.bootstrap.jeaves.Jeaves;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.Locale;
import okhttp3.Headers;
import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;

/** Records OkHttp calls (as the application sees them) for Jeaves. */
final class JeavesInterceptor {

  private static final long MAX_PEEK = 1024 * 1024;

  static Response intercept(Interceptor.Chain chain) throws IOException {
    HttpStep step = Jeaves.startHttpStep();
    Request request = chain.request();
    if (step == null) {
      return chain.proceed(request);
    }
    try {
      recordRequest(step.request(), request);
    } catch (RuntimeException ignored) {
      // never break the call
    }
    Response response;
    try {
      response = chain.proceed(request);
    } catch (IOException | RuntimeException e) {
      step.response().setError(e);
      throw e;
    }
    try {
      recordResponse(step.response(), response);
    } catch (IOException | RuntimeException ignored) {
      // never break the call
    }
    return response;
  }

  private static void recordRequest(HttpMessage message, Request request) {
    message.setStartLine(request.method() + " " + request.url() + " HTTP/1.1");
    RequestBody body = request.body();
    if (body != null) {
      MediaType contentType = body.contentType();
      if (contentType != null && request.header("Content-Type") == null) {
        message.addHeader("Content-Type", contentType.toString());
      }
    }
    addHeaders(message, request.headers());
    if (body == null) {
      return;
    }
    if (isOneShot(body)) {
      message.body().setText("<request body not captured: one-shot request body>");
      return;
    }
    try {
      Buffer buffer = new Buffer();
      body.writeTo(buffer);
      message.body().write(buffer.readByteArray());
    } catch (IOException e) {
      message.body().setText("<request body not captured: " + e + ">");
    }
  }

  private static void recordResponse(HttpMessage message, Response response) throws IOException {
    message.setStartLine(
        protocol(response.protocol().toString())
            + " "
            + response.code()
            + (response.message() == null || response.message().isEmpty()
                ? ""
                : " " + response.message()));
    addHeaders(message, response.headers());
    ResponseBody body = response.body();
    if (body == null) {
      return;
    }
    MediaType contentType = body.contentType();
    if (contentType != null && "event-stream".equals(contentType.subtype())) {
      message.body().setText("<response body not captured: event stream>");
      return;
    }
    // peekBody buffers without consuming the body the application reads
    message.body().write(response.peekBody(MAX_PEEK).bytes());
  }

  private static String protocol(String protocol) {
    switch (protocol) {
      case "h2":
      case "h2_prior_knowledge":
        return "HTTP/2";
      case "spdy/3.1":
        return "SPDY/3.1";
      default:
        return protocol.toUpperCase(Locale.ROOT);
    }
  }

  private static void addHeaders(HttpMessage message, Headers headers) {
    for (int i = 0; i < headers.size(); i++) {
      message.addHeader(headers.name(i), headers.value(i));
    }
  }

  /** {@code RequestBody.isOneShot()} only exists in newer OkHttp versions. */
  private static boolean isOneShot(RequestBody body) {
    try {
      Method method = body.getClass().getMethod("isOneShot");
      Object result = method.invoke(body);
      if (Boolean.TRUE.equals(result)) {
        return true;
      }
      Method duplex = body.getClass().getMethod("isDuplex");
      return Boolean.TRUE.equals(duplex.invoke(body));
    } catch (ReflectiveOperationException | RuntimeException e) {
      return false;
    }
  }

  private JeavesInterceptor() {}
}
