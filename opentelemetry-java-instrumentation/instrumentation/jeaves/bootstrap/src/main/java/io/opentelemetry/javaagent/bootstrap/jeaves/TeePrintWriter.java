package io.opentelemetry.javaagent.bootstrap.jeaves;

import java.io.PrintWriter;

/** A writer that records the characters written through it. */
final class TeePrintWriter extends PrintWriter {

  private final PrintWriter delegate;
  private final BodyCapture capture;

  TeePrintWriter(PrintWriter delegate, BodyCapture capture) {
    super(delegate);
    this.delegate = delegate;
    this.capture = capture;
  }

  @Override
  public void write(int c) {
    boolean outermost = Jeaves.enterIo();
    try {
      if (outermost) {
        capture.writeChar(c);
      }
      delegate.write(c);
    } finally {
      Jeaves.exitIo();
    }
  }

  @Override
  public void write(char[] buf, int off, int len) {
    boolean outermost = Jeaves.enterIo();
    try {
      if (outermost) {
        capture.writeChars(buf, off, len);
      }
      delegate.write(buf, off, len);
    } finally {
      Jeaves.exitIo();
    }
  }

  @Override
  public void write(String s, int off, int len) {
    boolean outermost = Jeaves.enterIo();
    try {
      if (outermost) {
        capture.writeChars(s, off, len);
      }
      delegate.write(s, off, len);
    } finally {
      Jeaves.exitIo();
    }
  }

  @Override
  public void println() {
    write(System.lineSeparator());
  }

  @Override
  public void flush() {
    delegate.flush();
  }

  @Override
  public void close() {
    delegate.close();
  }

  @Override
  public boolean checkError() {
    return delegate.checkError() || super.checkError();
  }
}
