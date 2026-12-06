package io.opentelemetry.javaagent.instrumentation.httpurlconnection;

import static io.opentelemetry.javaagent.extension.matcher.AgentElementMatchers.extendsClass;
import static net.bytebuddy.matcher.ElementMatchers.isPublic;
import static net.bytebuddy.matcher.ElementMatchers.nameStartsWith;
import static net.bytebuddy.matcher.ElementMatchers.named;
import static net.bytebuddy.matcher.ElementMatchers.namedOneOf;
import static net.bytebuddy.matcher.ElementMatchers.not;
import static net.bytebuddy.matcher.ElementMatchers.takesNoArguments;

import io.opentelemetry.javaagent.bootstrap.jeaves.Jeaves;
import io.opentelemetry.javaagent.extension.instrumentation.TypeInstrumentation;
import io.opentelemetry.javaagent.extension.instrumentation.TypeTransformer;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import javax.annotation.Nullable;
import net.bytebuddy.asm.Advice.AssignReturned;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.description.type.TypeDescription;
import net.bytebuddy.matcher.ElementMatcher;

/** Records {@link HttpURLConnection} calls, including bodies, for Jeaves. */
class JeavesHttpUrlConnectionInstrumentation implements TypeInstrumentation {

  @Override
  public ElementMatcher<TypeDescription> typeMatcher() {
    return nameStartsWith("java.net.")
        .or(nameStartsWith("sun.net"))
        .or(named("weblogic.net.http.HttpURLConnection"))
        .and(not(named("sun.net.www.protocol.https.HttpsURLConnectionImpl")))
        .and(extendsClass(named("java.net.HttpURLConnection")));
  }

  @Override
  public void transform(TypeTransformer transformer) {
    String prefix = getClass().getName();
    transformer.applyAdviceToMethod(
        isPublic().and(namedOneOf("connect", "getResponseCode")).and(takesNoArguments()),
        prefix + "$ConnectAdvice");
    transformer.applyAdviceToMethod(
        isPublic().and(named("getOutputStream")).and(takesNoArguments()),
        prefix + "$GetOutputStreamAdvice");
    transformer.applyAdviceToMethod(
        isPublic().and(namedOneOf("getInputStream", "getErrorStream")).and(takesNoArguments()),
        prefix + "$GetInputStreamAdvice");
  }

  @SuppressWarnings("unused")
  public static class ConnectAdvice {

    @Advice.OnMethodEnter(suppress = Throwable.class, inline = false)
    public static boolean onEnter(@Advice.This HttpURLConnection connection) {
      return Jeaves.isEnabled() && JeavesHttpUrl.enter(connection);
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class, inline = false)
    public static void onExit(
        @Advice.This HttpURLConnection connection,
        @Advice.Origin("#m") String methodName,
        @Advice.FieldValue("responseCode") int responseCode,
        @Advice.Thrown @Nullable Throwable throwable,
        @Advice.Enter boolean outermost) {
      if (outermost) {
        JeavesHttpUrl.exit(
            connection, methodName.equals("getResponseCode"), responseCode, throwable);
      }
    }
  }

  @SuppressWarnings("unused")
  public static class GetOutputStreamAdvice {

    @Advice.OnMethodEnter(suppress = Throwable.class, inline = false)
    public static boolean onEnter(@Advice.This HttpURLConnection connection) {
      return Jeaves.isEnabled() && JeavesHttpUrl.enter(connection);
    }

    @Nullable
    @AssignReturned.ToReturned
    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class, inline = false)
    public static OutputStream onExit(
        @Advice.This HttpURLConnection connection,
        @Advice.Return @Nullable OutputStream stream,
        @Advice.FieldValue("responseCode") int responseCode,
        @Advice.Thrown @Nullable Throwable throwable,
        @Advice.Enter boolean outermost) {
      if (!outermost) {
        return stream;
      }
      JeavesHttpUrl.exit(connection, false, responseCode, throwable);
      return JeavesHttpUrl.wrapOutputStream(connection, stream);
    }
  }

  @SuppressWarnings("unused")
  public static class GetInputStreamAdvice {

    @Advice.OnMethodEnter(suppress = Throwable.class, inline = false)
    public static boolean onEnter(@Advice.This HttpURLConnection connection) {
      return Jeaves.isEnabled() && JeavesHttpUrl.enter(connection);
    }

    @Nullable
    @AssignReturned.ToReturned
    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class, inline = false)
    public static InputStream onExit(
        @Advice.This HttpURLConnection connection,
        @Advice.Return @Nullable InputStream stream,
        @Advice.FieldValue("responseCode") int responseCode,
        @Advice.Thrown @Nullable Throwable throwable,
        @Advice.Enter boolean outermost) {
      if (!outermost) {
        return stream;
      }
      JeavesHttpUrl.exit(connection, true, responseCode, throwable);
      return JeavesHttpUrl.wrapInputStream(connection, stream);
    }
  }
}
