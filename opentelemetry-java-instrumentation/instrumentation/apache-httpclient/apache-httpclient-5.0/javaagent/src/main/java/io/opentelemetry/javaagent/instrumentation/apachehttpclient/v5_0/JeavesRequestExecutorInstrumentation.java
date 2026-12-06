package io.opentelemetry.javaagent.instrumentation.apachehttpclient.v5_0;

import static io.opentelemetry.javaagent.extension.matcher.AgentElementMatchers.extendsClass;
import static io.opentelemetry.javaagent.extension.matcher.AgentElementMatchers.hasClassesNamed;
import static net.bytebuddy.matcher.ElementMatchers.isPublic;
import static net.bytebuddy.matcher.ElementMatchers.named;
import static net.bytebuddy.matcher.ElementMatchers.takesArgument;

import io.opentelemetry.javaagent.bootstrap.CallDepth;
import io.opentelemetry.javaagent.bootstrap.jeaves.BodyCapture;
import io.opentelemetry.javaagent.bootstrap.jeaves.HttpMessage;
import io.opentelemetry.javaagent.bootstrap.jeaves.HttpStep;
import io.opentelemetry.javaagent.bootstrap.jeaves.Jeaves;
import io.opentelemetry.javaagent.bootstrap.jeaves.TeeInputStream;
import io.opentelemetry.javaagent.bootstrap.jeaves.TeeOutputStream;
import io.opentelemetry.javaagent.extension.instrumentation.TypeInstrumentation;
import io.opentelemetry.javaagent.extension.instrumentation.TypeTransformer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URISyntaxException;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.annotation.Nullable;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.description.type.TypeDescription;
import net.bytebuddy.matcher.ElementMatcher;
import org.apache.hc.core5.http.ClassicHttpRequest;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.ProtocolVersion;
import org.apache.hc.core5.http.io.entity.HttpEntityWrapper;

/**
 * Records every request/response exchanged on the wire by the Apache HttpClient 5 classic client
 * (after redirects, retries and protocol interceptors), including bodies, for Jeaves.
 */
class JeavesRequestExecutorInstrumentation implements TypeInstrumentation {

  private static final String EXECUTOR = "org.apache.hc.core5.http.impl.io.HttpRequestExecutor";

  @Override
  public ElementMatcher<ClassLoader> classLoaderOptimization() {
    return hasClassesNamed(EXECUTOR);
  }

  @Override
  public ElementMatcher<TypeDescription> typeMatcher() {
    return named(EXECUTOR).or(extendsClass(named(EXECUTOR)));
  }

  @Override
  public void transform(TypeTransformer transformer) {
    transformer.applyAdviceToMethod(
        named("execute")
            .and(isPublic())
            .and(takesArgument(0, named("org.apache.hc.core5.http.ClassicHttpRequest"))),
        getClass().getName() + "$ExecuteAdvice");
  }

  @SuppressWarnings("unused")
  public static class ExecuteAdvice {

    @Advice.OnMethodEnter(suppress = Throwable.class, inline = false)
    public static Object[] onEnter(@Advice.Argument(0) ClassicHttpRequest request) {
      if (!Jeaves.isEnabled()) {
        return new Object[] {null, null};
      }
      // the execute overloads delegate to each other
      CallDepth callDepth = CallDepth.forClass(JeavesRequestExecutorInstrumentation.class);
      if (callDepth.getAndIncrement() > 0) {
        return new Object[] {null, callDepth};
      }
      HttpStep step = Jeaves.startHttpStep();
      if (step != null) {
        Helper.recordRequest(step.request(), request);
      }
      return new Object[] {step, callDepth};
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class, inline = false)
    public static void onExit(
        @Advice.Return @Nullable ClassicHttpResponse response,
        @Advice.Thrown @Nullable Throwable throwable,
        @Advice.Enter Object[] enterResult) {
      CallDepth callDepth = (CallDepth) enterResult[1];
      if (callDepth == null || callDepth.decrementAndGet() > 0) {
        return;
      }
      HttpStep step = (HttpStep) enterResult[0];
      if (step == null) {
        return;
      }
      if (throwable != null || response == null) {
        step.response().setError(throwable);
        return;
      }
      Helper.recordResponse(step.response(), response);
    }
  }

  /** Helper class injected into the application class loader. */
  public static final class Helper {

    static void recordRequest(HttpMessage message, ClassicHttpRequest request) {
      String uri;
      try {
        uri = request.getUri().toString();
      } catch (URISyntaxException | RuntimeException e) {
        uri = request.getRequestUri();
      }
      message.setStartLine(request.getMethod() + " " + uri + " " + version(request.getVersion()));
      for (Header header : request.getHeaders()) {
        message.addHeader(header.getName(), header.getValue());
      }
      HttpEntity entity = request.getEntity();
      if (entity != null && !(entity instanceof Entity)) {
        request.setEntity(new Entity(entity, message.body()));
      }
    }

    static void recordResponse(HttpMessage message, ClassicHttpResponse response) {
      String reason = response.getReasonPhrase();
      message.setStartLine(
          version(response.getVersion())
              + " "
              + response.getCode()
              + (reason == null || reason.isEmpty() ? "" : " " + reason));
      for (Header header : response.getHeaders()) {
        message.addHeader(header.getName(), header.getValue());
      }
      HttpEntity entity = response.getEntity();
      if (entity != null && !(entity instanceof Entity)) {
        response.setEntity(new Entity(entity, message.body()));
      }
    }

    private static String version(@Nullable ProtocolVersion version) {
      return version == null ? "HTTP/1.1" : version.toString();
    }

    private Helper() {}
  }

  /** Tees the content of an entity into a body capture the first time it is consumed. */
  public static final class Entity extends HttpEntityWrapper {
    private final BodyCapture capture;
    private final AtomicBoolean captured = new AtomicBoolean();

    Entity(HttpEntity entity, BodyCapture capture) {
      super(entity);
      this.capture = capture;
    }

    @Override
    public InputStream getContent() throws IOException {
      InputStream content = super.getContent();
      if (content != null && captured.compareAndSet(false, true)) {
        return new TeeInputStream(content, capture);
      }
      return content;
    }

    @Override
    public void writeTo(OutputStream out) throws IOException {
      if (captured.compareAndSet(false, true)) {
        super.writeTo(new TeeOutputStream(out, capture));
      } else {
        super.writeTo(out);
      }
    }
  }
}
