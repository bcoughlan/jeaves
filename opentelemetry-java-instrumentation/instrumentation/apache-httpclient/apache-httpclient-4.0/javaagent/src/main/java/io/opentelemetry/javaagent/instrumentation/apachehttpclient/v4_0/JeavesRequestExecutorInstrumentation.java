package io.opentelemetry.javaagent.instrumentation.apachehttpclient.v4_0;

import static io.opentelemetry.javaagent.extension.matcher.AgentElementMatchers.extendsClass;
import static io.opentelemetry.javaagent.extension.matcher.AgentElementMatchers.hasClassesNamed;
import static net.bytebuddy.matcher.ElementMatchers.isPublic;
import static net.bytebuddy.matcher.ElementMatchers.named;
import static net.bytebuddy.matcher.ElementMatchers.takesArgument;
import static net.bytebuddy.matcher.ElementMatchers.takesArguments;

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
import java.util.concurrent.atomic.AtomicBoolean;
import javax.annotation.Nullable;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.description.type.TypeDescription;
import net.bytebuddy.matcher.ElementMatcher;
import org.apache.http.Header;
import org.apache.http.HttpEntity;
import org.apache.http.HttpEntityEnclosingRequest;
import org.apache.http.HttpHost;
import org.apache.http.HttpRequest;
import org.apache.http.HttpResponse;
import org.apache.http.entity.HttpEntityWrapper;
import org.apache.http.protocol.HttpContext;

/**
 * Records every request/response exchanged on the wire by Apache HttpClient 4 (after redirects,
 * retries and protocol interceptors), including bodies, for Jeaves.
 */
class JeavesRequestExecutorInstrumentation implements TypeInstrumentation {

  @Override
  public ElementMatcher<ClassLoader> classLoaderOptimization() {
    return hasClassesNamed("org.apache.http.protocol.HttpRequestExecutor");
  }

  @Override
  public ElementMatcher<TypeDescription> typeMatcher() {
    return named("org.apache.http.protocol.HttpRequestExecutor")
        .or(extendsClass(named("org.apache.http.protocol.HttpRequestExecutor")));
  }

  @Override
  public void transform(TypeTransformer transformer) {
    transformer.applyAdviceToMethod(
        named("execute")
            .and(isPublic())
            .and(takesArguments(3))
            .and(takesArgument(0, named("org.apache.http.HttpRequest")))
            .and(takesArgument(1, named("org.apache.http.HttpClientConnection")))
            .and(takesArgument(2, named("org.apache.http.protocol.HttpContext"))),
        getClass().getName() + "$ExecuteAdvice");
  }

  @SuppressWarnings("unused")
  public static class ExecuteAdvice {

    @Nullable
    @Advice.OnMethodEnter(suppress = Throwable.class, inline = false)
    public static HttpStep onEnter(
        @Advice.Argument(0) HttpRequest request, @Advice.Argument(2) HttpContext context) {
      if (!Jeaves.isEnabled()) {
        return null;
      }
      HttpStep step = Jeaves.startHttpStep();
      if (step != null) {
        Helper.recordRequest(step.request(), request, context);
      }
      return step;
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class, inline = false)
    public static void onExit(
        @Advice.Return @Nullable HttpResponse response,
        @Advice.Thrown @Nullable Throwable throwable,
        @Advice.Enter @Nullable HttpStep step) {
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

    static void recordRequest(HttpMessage message, HttpRequest request, HttpContext context) {
      String uri = request.getRequestLine().getUri();
      if (uri.startsWith("/")) {
        Object target = context.getAttribute("http.target_host");
        if (target instanceof HttpHost) {
          uri = ((HttpHost) target).toURI() + uri;
        }
      }
      message.setStartLine(
          request.getRequestLine().getMethod()
              + " "
              + uri
              + " "
              + request.getRequestLine().getProtocolVersion());
      for (Header header : request.getAllHeaders()) {
        message.addHeader(header.getName(), header.getValue());
      }
      if (request instanceof HttpEntityEnclosingRequest) {
        HttpEntityEnclosingRequest enclosing = (HttpEntityEnclosingRequest) request;
        HttpEntity entity = enclosing.getEntity();
        if (entity != null && !(entity instanceof Entity)) {
          enclosing.setEntity(new Entity(entity, message.body()));
        }
      }
    }

    static void recordResponse(HttpMessage message, HttpResponse response) {
      message.setStartLine(response.getStatusLine().toString().trim());
      for (Header header : response.getAllHeaders()) {
        message.addHeader(header.getName(), header.getValue());
      }
      HttpEntity entity = response.getEntity();
      if (entity != null && !(entity instanceof Entity)) {
        response.setEntity(new Entity(entity, message.body()));
      }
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
