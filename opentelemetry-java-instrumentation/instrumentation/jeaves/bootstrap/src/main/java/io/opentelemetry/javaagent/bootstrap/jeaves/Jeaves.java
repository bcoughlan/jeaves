package io.opentelemetry.javaagent.bootstrap.jeaves;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.ContextKey;
import io.opentelemetry.instrumentation.api.internal.cache.Cache;
import javax.annotation.Nullable;

/**
 * Entry point used by instrumentations to record traffic for Jeaves.
 *
 * <p>An {@link Exchange} is started by HTTP server instrumentation for every sampled inbound
 * request and stored in the OpenTelemetry {@link Context}. Since the agent propagates the context
 * across threads, HTTP client and JDBC instrumentation can find the exchange they belong to with
 * {@link #current()} and add steps to it.
 */
public final class Jeaves {

  private static final ContextKey<Exchange> KEY = ContextKey.named("jeaves-exchange");

  private static final Cache<Object, BodyCapture> streams = Cache.weak();

  private static final ThreadLocal<int[]> ioDepth =
      new ThreadLocal<int[]>() {
        @Override
        protected int[] initialValue() {
          return new int[1];
        }
      };

  public static boolean isEnabled() {
    return JeavesConfig.ENABLED;
  }

  /**
   * Starts recording an inbound request handled in the given context, unless recording is disabled
   * or the trace was not sampled. Use {@link #store(Context, Exchange)} to attach the result to
   * the context.
   */
  @Nullable
  public static Exchange startExchange(Context context) {
    if (!JeavesConfig.ENABLED) {
      return null;
    }
    SpanContext spanContext = Span.fromContext(context).getSpanContext();
    if (!JeavesConfig.RECORD_UNSAMPLED && !spanContext.isSampled()) {
      return null;
    }
    return new Exchange();
  }

  public static Context store(Context context, Exchange exchange) {
    return context.with(KEY, exchange);
  }

  /** The exchange in the given context, if there is one that is still being recorded. */
  @Nullable
  public static Exchange fromContext(@Nullable Context context) {
    if (!JeavesConfig.ENABLED || context == null) {
      return null;
    }
    Exchange exchange = context.get(KEY);
    return exchange != null && !exchange.isFinished() ? exchange : null;
  }

  /** The exchange of the inbound request currently being handled, if it is being recorded. */
  @Nullable
  public static Exchange current() {
    if (!JeavesConfig.ENABLED) {
      return null;
    }
    return fromContext(Context.current());
  }

  /** Starts an outbound HTTP step in the current exchange, if there is one. */
  @Nullable
  public static HttpStep startHttpStep() {
    Exchange exchange = current();
    return exchange != null ? exchange.newHttpStep() : null;
  }

  /** Starts a database step in the current exchange, if there is one. */
  @Nullable
  public static DbStep startDbStep() {
    Exchange exchange = current();
    return exchange != null ? exchange.newDbStep() : null;
  }

  // ---- body capture of streams that are instrumented directly (e.g. ServletInputStream) ----

  static void registerStream(Object stream, BodyCapture capture) {
    streams.put(stream, capture);
  }

  static void unregisterStream(Object stream) {
    streams.remove(stream);
  }

  /**
   * Called on entry to an instrumented read or write method. Returns true when this is the
   * outermost body I/O call on this thread; only outermost calls are captured, so that streams
   * delegating to other captured streams (or a writer to its stream) are not captured twice.
   */
  public static boolean enterIo() {
    if (!JeavesConfig.ENABLED) {
      return false;
    }
    int[] depth = ioDepth.get();
    return depth[0]++ == 0;
  }

  public static void exitIo() {
    if (!JeavesConfig.ENABLED) {
      return;
    }
    int[] depth = ioDepth.get();
    if (depth[0] > 0) {
      depth[0]--;
    }
  }

  /** {@code read()} returned {@code value}, or {@code write(int)} was called with it. */
  public static void onByte(Object stream, int value, boolean read) {
    if (read && value < 0) {
      return;
    }
    BodyCapture capture = streams.get(stream);
    if (capture != null) {
      capture.write(value);
    }
  }

  /** {@code read(b, off, len)} returned {@code count}, or {@code write(b, off, count)}. */
  public static void onBytes(Object stream, @Nullable byte[] buffer, int offset, int count) {
    if (count <= 0) {
      return;
    }
    BodyCapture capture = streams.get(stream);
    if (capture != null) {
      capture.write(buffer, offset, count);
    }
  }

  private Jeaves() {}
}
