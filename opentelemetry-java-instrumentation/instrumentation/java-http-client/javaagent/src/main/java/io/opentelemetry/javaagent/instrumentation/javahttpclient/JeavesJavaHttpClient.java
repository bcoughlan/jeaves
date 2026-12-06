package io.opentelemetry.javaagent.instrumentation.javahttpclient;

import io.opentelemetry.javaagent.bootstrap.jeaves.BodyCapture;
import io.opentelemetry.javaagent.bootstrap.jeaves.HttpMessage;
import io.opentelemetry.javaagent.bootstrap.jeaves.HttpStep;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import javax.annotation.Nullable;

/** Helpers to record {@link HttpClient} calls for Jeaves. */
public final class JeavesJavaHttpClient {

  static void recordRequest(HttpStep step, HttpRequest request) {
    HttpMessage message = step.request();
    String version = request.version().map(JeavesJavaHttpClient::version).orElse("HTTP/1.1");
    message.setStartLine(request.method() + " " + request.uri() + " " + version);
    addHeaders(message, request.headers());
    Optional<HttpRequest.BodyPublisher> publisher = request.bodyPublisher();
    if (publisher.isPresent()) {
      captureReplayableBody(publisher.get(), message.body());
    }
  }

  static void onResult(HttpStep step, @Nullable Object result, @Nullable Throwable throwable) {
    if (throwable != null) {
      step.response().setError(throwable);
    } else if (result instanceof HttpResponse) {
      recordResponse(step, (HttpResponse<?>) result);
    } else if (result instanceof CompletableFuture) {
      ((CompletableFuture<?>) result)
          .whenComplete((response, error) -> onResult(step, response, error));
    }
  }

  static void recordResponse(HttpStep step, HttpResponse<?> response) {
    HttpMessage message = step.response();
    message.setStartLine(version(response.version()) + " " + response.statusCode());
    message.clearHeaders();
    addHeaders(message, response.headers());
  }

  private static void addHeaders(HttpMessage message, HttpHeaders headers) {
    for (Map.Entry<String, List<String>> entry : headers.map().entrySet()) {
      for (String value : entry.getValue()) {
        message.addHeader(entry.getKey(), value);
      }
    }
  }

  private static String version(HttpClient.Version version) {
    return version == HttpClient.Version.HTTP_2 ? "HTTP/2" : "HTTP/1.1";
  }

  /**
   * The request body publisher can't be teed without rebuilding the request, but the publishers
   * created by {@code BodyPublishers.ofString/ofByteArray/ofFile/noBody} can be subscribed to
   * again without side effects, so read the body from them directly.
   */
  private static void captureReplayableBody(
      HttpRequest.BodyPublisher publisher, BodyCapture capture) {
    if (publisher.contentLength() == 0) {
      return;
    }
    if (!isReplayable(publisher.getClass())) {
      capture.setText("<request body not captured: streaming body publisher>");
      return;
    }
    CountDownLatch done = new CountDownLatch(1);
    publisher.subscribe(
        new Flow.Subscriber<ByteBuffer>() {
          @Override
          public void onSubscribe(Flow.Subscription subscription) {
            subscription.request(Long.MAX_VALUE);
          }

          @Override
          public void onNext(ByteBuffer item) {
            capture.write(item);
          }

          @Override
          public void onError(Throwable throwable) {
            done.countDown();
          }

          @Override
          public void onComplete() {
            done.countDown();
          }
        });
    try {
      done.await(1, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private static boolean isReplayable(Class<?> clazz) {
    for (Class<?> c = clazz; c != null && c != Object.class; c = c.getSuperclass()) {
      String name = c.getName();
      if (name.startsWith("jdk.internal.net.http.RequestPublishers$")
          && (name.endsWith("$ByteArrayPublisher")
              || name.endsWith("$StringPublisher")
              || name.endsWith("$FilePublisher")
              || name.endsWith("$EmptyPublisher"))) {
        return true;
      }
    }
    return false;
  }

  static <T> HttpResponse.BodyHandler<T> wrap(HttpResponse.BodyHandler<T> handler, HttpStep step) {
    return new Handler<>(handler, step.response().body());
  }

  /** Tees the response body bytes into the capture. */
  static final class Handler<T> implements HttpResponse.BodyHandler<T> {
    private final HttpResponse.BodyHandler<T> delegate;
    private final BodyCapture capture;

    Handler(HttpResponse.BodyHandler<T> delegate, BodyCapture capture) {
      this.delegate = delegate;
      this.capture = capture;
    }

    @Override
    public HttpResponse.BodySubscriber<T> apply(HttpResponse.ResponseInfo responseInfo) {
      HttpResponse.BodySubscriber<T> subscriber = delegate.apply(responseInfo);
      return subscriber == null ? null : new Subscriber<>(subscriber, capture);
    }
  }

  private static final class Subscriber<T> implements HttpResponse.BodySubscriber<T> {
    private final HttpResponse.BodySubscriber<T> delegate;
    private final BodyCapture capture;

    Subscriber(HttpResponse.BodySubscriber<T> delegate, BodyCapture capture) {
      this.delegate = delegate;
      this.capture = capture;
    }

    @Override
    public CompletionStage<T> getBody() {
      return delegate.getBody();
    }

    @Override
    public void onSubscribe(Flow.Subscription subscription) {
      delegate.onSubscribe(subscription);
    }

    @Override
    public void onNext(@Nullable List<ByteBuffer> item) {
      if (item != null) {
        for (ByteBuffer buffer : item) {
          capture.write(buffer);
        }
      }
      delegate.onNext(item);
    }

    @Override
    public void onError(Throwable throwable) {
      delegate.onError(throwable);
    }

    @Override
    public void onComplete() {
      delegate.onComplete();
    }
  }

  private JeavesJavaHttpClient() {}
}
