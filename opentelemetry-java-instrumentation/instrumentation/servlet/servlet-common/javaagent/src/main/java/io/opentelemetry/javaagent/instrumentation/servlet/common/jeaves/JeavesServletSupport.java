package io.opentelemetry.javaagent.instrumentation.servlet.common.jeaves;

import io.opentelemetry.context.Context;
import io.opentelemetry.instrumentation.servlet.common.internal.ServletAccessor;
import io.opentelemetry.instrumentation.servlet.common.internal.ServletAsyncListener;
import io.opentelemetry.javaagent.bootstrap.jeaves.Exchange;
import io.opentelemetry.javaagent.bootstrap.jeaves.HttpMessage;
import io.opentelemetry.javaagent.bootstrap.jeaves.Jeaves;
import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.annotation.Nullable;

/**
 * Records inbound servlet requests for Jeaves.
 *
 * <p>An {@link Exchange} is started on the outermost servlet/filter invocation of a sampled
 * request (whichever instrumentation created the server span), attached to the context and to the
 * request, and finished when the outermost invocation returns, or when the async request completes.
 * Request and response bodies are captured by {@link JeavesServletBodyInstrumentation}.
 */
public final class JeavesServletSupport<REQUEST, RESPONSE> {

  private static final String EXCHANGE_ATTRIBUTE = "io.opentelemetry.javaagent.jeaves.Exchange";

  private final ServletAccessor<REQUEST, RESPONSE> accessor;

  public JeavesServletSupport(ServletAccessor<REQUEST, RESPONSE> accessor) {
    this.accessor = accessor;
  }

  /** Starts (or resumes, for async dispatches) recording the request. */
  public Context start(Context context, REQUEST request, RESPONSE response) {
    if (!Jeaves.isEnabled()) {
      return context;
    }
    try {
      Exchange exchange = getExchange(request);
      if (exchange != null) {
        exchange.setServletResponse(response);
        return exchange.isFinished() || Jeaves.fromContext(context) == exchange
            ? context
            : Jeaves.store(context, exchange);
      }
      exchange = Jeaves.startExchange(context);
      if (exchange == null) {
        return context;
      }
      exchange.setServletResponse(response);
      recordRequestHead(exchange.request(), request);
      accessor.setRequestAttribute(request, EXCHANGE_ATTRIBUTE, exchange);
      return Jeaves.store(context, exchange);
    } catch (RuntimeException e) {
      return context;
    }
  }

  /** Called when the outermost servlet/filter invocation returns. */
  public void end(REQUEST request, RESPONSE response, @Nullable Throwable throwable) {
    if (!Jeaves.isEnabled()) {
      return;
    }
    Exchange exchange = getExchange(request);
    if (exchange == null || exchange.isFinished() || exchange.isAsync()) {
      return;
    }
    if (throwable != null) {
      // the container turns uncaught exceptions into a 500 response (after we return)
      exchange.response().setError(throwable);
      if (!accessor.isResponseCommitted(response)) {
        recordResponseHead(exchange.response(), request, response);
        exchange.response().setStartLine(accessor.getRequestProtocol(request) + " 500");
        recordFormBody(exchange.request(), request);
        exchange.finish();
        return;
      }
    }
    finish(exchange, request, response);
  }

  /** Called when the application starts async processing of the request. */
  public void startAsync(REQUEST request) {
    if (!Jeaves.isEnabled()) {
      return;
    }
    Exchange exchange = getExchange(request);
    if (exchange == null || exchange.isFinished() || exchange.isAsync()) {
      return;
    }
    exchange.setAsync();
    accessor.addRequestAsyncListener(
        request, new AsyncListener(exchange, request), exchange.getServletResponse());
  }

  @Nullable
  private Exchange getExchange(REQUEST request) {
    Object exchange = accessor.getRequestAttribute(request, EXCHANGE_ATTRIBUTE);
    return exchange instanceof Exchange ? (Exchange) exchange : null;
  }

  private void recordRequestHead(HttpMessage message, REQUEST request) {
    StringBuilder target = new StringBuilder();
    target.append(accessor.getRequestUri(request));
    String query = accessor.getRequestQueryString(request);
    if (query != null && !query.isEmpty()) {
      target.append('?').append(query);
    }
    message.setStartLine(
        accessor.getRequestMethod(request)
            + " "
            + target
            + " "
            + accessor.getRequestProtocol(request));
    for (String name : accessor.getRequestHeaderNames(request)) {
      for (String value : accessor.getRequestHeaderValues(request, name)) {
        message.addHeader(name, value);
      }
    }
  }

  @SuppressWarnings("unchecked") // the stored response is the RESPONSE passed to start()
  private void finish(Exchange exchange, REQUEST request, @Nullable RESPONSE response) {
    if (exchange.isFinished()) {
      return;
    }
    try {
      if (response == null) {
        response = (RESPONSE) exchange.getServletResponse();
      }
      recordFormBody(exchange.request(), request);
      if (response != null) {
        recordResponseHead(exchange.response(), request, response);
      }
    } catch (RuntimeException ignored) {
      // record what we have
    }
    exchange.finish();
  }

  private void recordResponseHead(HttpMessage message, REQUEST request, RESPONSE response) {
    message.setStartLine(
        accessor.getRequestProtocol(request) + " " + accessor.getResponseStatus(response));
    message.clearHeaders();
    boolean hasContentType = false;
    for (String name : accessor.getResponseHeaderNames(response)) {
      if ("content-type".equalsIgnoreCase(name)) {
        hasContentType = true;
      }
      for (String value : accessor.getResponseHeaderValues(response, name)) {
        message.addHeader(name, value);
      }
    }
    if (!hasContentType) {
      String contentType = accessor.getResponseContentType(response);
      if (contentType != null) {
        message.addHeader("Content-Type", contentType);
      }
    }
  }

  /**
   * Form posts are usually consumed by the container when the application calls getParameter(),
   * bypassing the input stream we capture. Reconstruct the body from the parameters in that case.
   */
  private void recordFormBody(HttpMessage message, REQUEST request) {
    if (!message.body().isEmpty()) {
      return;
    }
    String contentType = accessor.getRequestHeader(request, "Content-Type");
    if (contentType == null
        || !contentType.toLowerCase(Locale.ROOT).startsWith("application/x-www-form-urlencoded")) {
      return;
    }
    // the servlet spec default when the client did not send a charset
    String charset = accessor.getRequestCharacterEncoding(request);
    if (charset == null) {
      charset = "ISO-8859-1";
    }
    List<String> queryPairs = new ArrayList<>();
    String query = accessor.getRequestQueryString(request);
    if (query != null) {
      for (String pair : query.split("&")) {
        queryPairs.add(decodePair(pair, charset));
      }
    }
    StringBuilder body = new StringBuilder();
    for (String name : accessor.getRequestParameterNames(request)) {
      for (String value : accessor.getRequestParameterValues(request, name)) {
        // parameters from the query string are not part of the body
        if (queryPairs.remove(name + "=" + value)) {
          continue;
        }
        if (body.length() > 0) {
          body.append('&');
        }
        body.append(encode(name, charset)).append('=').append(encode(value, charset));
      }
    }
    if (body.length() > 0) {
      message.body().setText(body.toString());
    }
  }

  private static String decodePair(String pair, String charset) {
    int eq = pair.indexOf('=');
    String name = eq >= 0 ? pair.substring(0, eq) : pair;
    String value = eq >= 0 ? pair.substring(eq + 1) : "";
    return decode(name, charset) + "=" + decode(value, charset);
  }

  private static String decode(String value, String charset) {
    try {
      return URLDecoder.decode(value, charset);
    } catch (UnsupportedEncodingException | IllegalArgumentException e) {
      return value;
    }
  }

  private static String encode(String value, String charset) {
    try {
      return URLEncoder.encode(value, charset);
    } catch (UnsupportedEncodingException e) {
      return value;
    }
  }

  private final class AsyncListener implements ServletAsyncListener<RESPONSE> {
    private final Exchange exchange;
    private final REQUEST request;

    AsyncListener(Exchange exchange, REQUEST request) {
      this.exchange = exchange;
      this.request = request;
    }

    @Override
    public void onComplete(@Nullable RESPONSE response) {
      finish(exchange, request, response);
    }

    @Override
    public void onTimeout(long timeout) {
      finish(exchange, request, null);
    }

    @Override
    public void onError(@Nullable Throwable throwable, @Nullable RESPONSE response) {
      exchange.response().setError(throwable);
      finish(exchange, request, response);
    }
  }
}
