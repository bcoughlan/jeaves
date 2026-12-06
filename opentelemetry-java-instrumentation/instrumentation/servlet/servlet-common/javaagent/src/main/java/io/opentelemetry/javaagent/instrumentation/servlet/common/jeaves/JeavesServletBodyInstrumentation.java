package io.opentelemetry.javaagent.instrumentation.servlet.common.jeaves;

import static io.opentelemetry.javaagent.extension.matcher.AgentElementMatchers.hasClassesNamed;
import static io.opentelemetry.javaagent.extension.matcher.AgentElementMatchers.hasSuperType;
import static io.opentelemetry.javaagent.extension.matcher.AgentElementMatchers.implementsInterface;
import static net.bytebuddy.matcher.ElementMatchers.isPublic;
import static net.bytebuddy.matcher.ElementMatchers.named;
import static net.bytebuddy.matcher.ElementMatchers.takesArgument;
import static net.bytebuddy.matcher.ElementMatchers.takesArguments;
import static net.bytebuddy.matcher.ElementMatchers.takesNoArguments;

import io.opentelemetry.javaagent.bootstrap.jeaves.Exchange;
import io.opentelemetry.javaagent.bootstrap.jeaves.Jeaves;
import io.opentelemetry.javaagent.extension.instrumentation.TypeInstrumentation;
import io.opentelemetry.javaagent.extension.instrumentation.TypeTransformer;
import java.io.BufferedReader;
import java.io.PrintWriter;
import javax.annotation.Nullable;
import net.bytebuddy.asm.Advice.AssignReturned;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.description.type.TypeDescription;
import net.bytebuddy.matcher.ElementMatcher;

/**
 * Captures servlet request and response bodies for Jeaves.
 *
 * <p>The streams handed out by {@code getInputStream()}/{@code getOutputStream()} are registered
 * with the current exchange and their read/write methods are instrumented; readers and writers
 * handed out by {@code getReader()}/{@code getWriter()} are wrapped. Only what the application
 * actually reads or writes is captured.
 */
public final class JeavesServletBodyInstrumentation {

  public static TypeInstrumentation request(String basePackageName) {
    return new Accessors(basePackageName + ".ServletRequest", "getInputStream", "getReader");
  }

  public static TypeInstrumentation response(String basePackageName) {
    return new Accessors(basePackageName + ".ServletResponse", "getOutputStream", "getWriter");
  }

  public static TypeInstrumentation inputStream(String basePackageName) {
    return new Streams(basePackageName + ".ServletInputStream", "read");
  }

  public static TypeInstrumentation outputStream(String basePackageName) {
    return new Streams(basePackageName + ".ServletOutputStream", "write");
  }

  private static class Accessors implements TypeInstrumentation {
    private final String interfaceName;
    private final String streamMethod;
    private final String charMethod;

    Accessors(String interfaceName, String streamMethod, String charMethod) {
      this.interfaceName = interfaceName;
      this.streamMethod = streamMethod;
      this.charMethod = charMethod;
    }

    @Override
    public ElementMatcher<ClassLoader> classLoaderOptimization() {
      return hasClassesNamed(interfaceName);
    }

    @Override
    public ElementMatcher<TypeDescription> typeMatcher() {
      return implementsInterface(named(interfaceName));
    }

    @Override
    public void transform(TypeTransformer transformer) {
      boolean request = streamMethod.equals("getInputStream");
      transformer.applyAdviceToMethod(
          named(streamMethod).and(takesNoArguments()).and(isPublic()),
          JeavesServletBodyInstrumentation.class.getName()
              + (request ? "$GetInputStreamAdvice" : "$GetOutputStreamAdvice"));
      transformer.applyAdviceToMethod(
          named(charMethod).and(takesNoArguments()).and(isPublic()),
          JeavesServletBodyInstrumentation.class.getName()
              + (request ? "$GetReaderAdvice" : "$GetWriterAdvice"));
    }
  }

  private static class Streams implements TypeInstrumentation {
    private final String className;
    private final String method;

    Streams(String className, String method) {
      this.className = className;
      this.method = method;
    }

    @Override
    public ElementMatcher<ClassLoader> classLoaderOptimization() {
      return hasClassesNamed(className);
    }

    @Override
    public ElementMatcher<TypeDescription> typeMatcher() {
      return hasSuperType(named(className));
    }

    @Override
    public void transform(TypeTransformer transformer) {
      String prefix = JeavesServletBodyInstrumentation.class.getName();
      if (method.equals("read")) {
        transformer.applyAdviceToMethod(
            named("read").and(takesNoArguments()).and(isPublic()), prefix + "$ReadByteAdvice");
        transformer.applyAdviceToMethod(
            named("read").and(takesArguments(byte[].class)).and(isPublic()),
            prefix + "$ReadBytesAdvice");
        transformer.applyAdviceToMethod(
            named("read")
                .and(takesArguments(3))
                .and(takesArgument(0, byte[].class))
                .and(takesArgument(1, int.class))
                .and(takesArgument(2, int.class))
                .and(isPublic()),
            prefix + "$ReadBytesOffsetAdvice");
      } else {
        transformer.applyAdviceToMethod(
            named("write").and(takesArguments(int.class)).and(isPublic()),
            prefix + "$WriteByteAdvice");
        transformer.applyAdviceToMethod(
            named("write").and(takesArguments(byte[].class)).and(isPublic()),
            prefix + "$WriteBytesAdvice");
        transformer.applyAdviceToMethod(
            named("write")
                .and(takesArguments(3))
                .and(takesArgument(0, byte[].class))
                .and(takesArgument(1, int.class))
                .and(takesArgument(2, int.class))
                .and(isPublic()),
            prefix + "$WriteBytesOffsetAdvice");
      }
    }
  }

  @SuppressWarnings("unused")
  public static class GetInputStreamAdvice {
    @Advice.OnMethodExit(suppress = Throwable.class, inline = false)
    public static void onExit(@Advice.Return @Nullable Object stream) {
      Exchange exchange = Jeaves.current();
      if (exchange != null) {
        exchange.registerRequestStream(stream);
      }
    }
  }

  @SuppressWarnings("unused")
  public static class GetOutputStreamAdvice {
    @Advice.OnMethodExit(suppress = Throwable.class, inline = false)
    public static void onExit(@Advice.Return @Nullable Object stream) {
      Exchange exchange = Jeaves.current();
      if (exchange != null) {
        exchange.registerResponseStream(stream);
      }
    }
  }

  @SuppressWarnings("unused")
  public static class GetReaderAdvice {
    @AssignReturned.ToReturned
    @Advice.OnMethodExit(suppress = Throwable.class, inline = false)
    public static BufferedReader onExit(@Advice.Return @Nullable BufferedReader reader) {
      Exchange exchange = Jeaves.current();
      if (exchange == null || reader == null) {
        return reader;
      }
      return exchange.wrapRequestReader(reader);
    }
  }

  @SuppressWarnings("unused")
  public static class GetWriterAdvice {
    @AssignReturned.ToReturned
    @Advice.OnMethodExit(suppress = Throwable.class, inline = false)
    public static PrintWriter onExit(@Advice.Return @Nullable PrintWriter writer) {
      Exchange exchange = Jeaves.current();
      if (exchange == null || writer == null) {
        return writer;
      }
      return exchange.wrapResponseWriter(writer);
    }
  }

  @SuppressWarnings("unused")
  public static class ReadByteAdvice {
    @Advice.OnMethodEnter(suppress = Throwable.class, inline = false)
    public static boolean onEnter() {
      return Jeaves.enterIo();
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class, inline = false)
    public static void onExit(
        @Advice.This Object stream,
        @Advice.Return int result,
        @Advice.Thrown @Nullable Throwable throwable,
        @Advice.Enter boolean outermost) {
      Jeaves.exitIo();
      if (outermost && throwable == null) {
        Jeaves.onByte(stream, result, true);
      }
    }
  }

  @SuppressWarnings("unused")
  public static class ReadBytesAdvice {
    @Advice.OnMethodEnter(suppress = Throwable.class, inline = false)
    public static boolean onEnter() {
      return Jeaves.enterIo();
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class, inline = false)
    public static void onExit(
        @Advice.This Object stream,
        @Advice.Argument(0) byte[] buffer,
        @Advice.Return int result,
        @Advice.Thrown @Nullable Throwable throwable,
        @Advice.Enter boolean outermost) {
      Jeaves.exitIo();
      if (outermost && throwable == null) {
        Jeaves.onBytes(stream, buffer, 0, result);
      }
    }
  }

  @SuppressWarnings("unused")
  public static class ReadBytesOffsetAdvice {
    @Advice.OnMethodEnter(suppress = Throwable.class, inline = false)
    public static boolean onEnter() {
      return Jeaves.enterIo();
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class, inline = false)
    public static void onExit(
        @Advice.This Object stream,
        @Advice.Argument(0) byte[] buffer,
        @Advice.Argument(1) int offset,
        @Advice.Return int result,
        @Advice.Thrown @Nullable Throwable throwable,
        @Advice.Enter boolean outermost) {
      Jeaves.exitIo();
      if (outermost && throwable == null) {
        Jeaves.onBytes(stream, buffer, offset, result);
      }
    }
  }

  @SuppressWarnings("unused")
  public static class WriteByteAdvice {
    @Advice.OnMethodEnter(suppress = Throwable.class, inline = false)
    public static boolean onEnter() {
      return Jeaves.enterIo();
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class, inline = false)
    public static void onExit(
        @Advice.This Object stream,
        @Advice.Argument(0) int value,
        @Advice.Thrown @Nullable Throwable throwable,
        @Advice.Enter boolean outermost) {
      Jeaves.exitIo();
      if (outermost && throwable == null) {
        Jeaves.onByte(stream, value, false);
      }
    }
  }

  @SuppressWarnings("unused")
  public static class WriteBytesAdvice {
    @Advice.OnMethodEnter(suppress = Throwable.class, inline = false)
    public static boolean onEnter() {
      return Jeaves.enterIo();
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class, inline = false)
    public static void onExit(
        @Advice.This Object stream,
        @Advice.Argument(0) @Nullable byte[] buffer,
        @Advice.Thrown @Nullable Throwable throwable,
        @Advice.Enter boolean outermost) {
      Jeaves.exitIo();
      if (outermost && throwable == null && buffer != null) {
        Jeaves.onBytes(stream, buffer, 0, buffer.length);
      }
    }
  }

  @SuppressWarnings("unused")
  public static class WriteBytesOffsetAdvice {
    @Advice.OnMethodEnter(suppress = Throwable.class, inline = false)
    public static boolean onEnter() {
      return Jeaves.enterIo();
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class, inline = false)
    public static void onExit(
        @Advice.This Object stream,
        @Advice.Argument(0) byte[] buffer,
        @Advice.Argument(1) int offset,
        @Advice.Argument(2) int length,
        @Advice.Thrown @Nullable Throwable throwable,
        @Advice.Enter boolean outermost) {
      Jeaves.exitIo();
      if (outermost && throwable == null) {
        Jeaves.onBytes(stream, buffer, offset, length);
      }
    }
  }

  private JeavesServletBodyInstrumentation() {}
}
