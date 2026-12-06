package io.opentelemetry.javaagent.bootstrap.jeaves;

import java.io.BufferedReader;
import java.io.IOException;
import javax.annotation.Nullable;

/** A reader that records the characters read through it. */
final class TeeBufferedReader extends BufferedReader {

  private final BufferedReader delegate;
  private final BodyCapture capture;

  TeeBufferedReader(BufferedReader delegate, BodyCapture capture) {
    super(delegate, 1);
    this.delegate = delegate;
    this.capture = capture;
  }

  @Override
  public int read() throws IOException {
    boolean outermost = Jeaves.enterIo();
    try {
      int c = delegate.read();
      if (outermost && c >= 0) {
        capture.writeChar(c);
      }
      return c;
    } finally {
      Jeaves.exitIo();
    }
  }

  @Override
  public int read(char[] cbuf, int off, int len) throws IOException {
    boolean outermost = Jeaves.enterIo();
    try {
      int n = delegate.read(cbuf, off, len);
      if (outermost && n > 0) {
        capture.writeChars(cbuf, off, n);
      }
      return n;
    } finally {
      Jeaves.exitIo();
    }
  }

  @Override
  @Nullable
  public String readLine() throws IOException {
    boolean outermost = Jeaves.enterIo();
    try {
      String line = delegate.readLine();
      if (outermost && line != null) {
        // the exact line terminator is unknown, assume \n
        capture.writeChars(line, 0, line.length());
        capture.writeChar('\n');
      }
      return line;
    } finally {
      Jeaves.exitIo();
    }
  }

  @Override
  public long skip(long n) throws IOException {
    return delegate.skip(n);
  }

  @Override
  public boolean ready() throws IOException {
    return delegate.ready();
  }

  @Override
  public boolean markSupported() {
    return delegate.markSupported();
  }

  @Override
  public void mark(int readAheadLimit) throws IOException {
    delegate.mark(readAheadLimit);
  }

  @Override
  public void reset() throws IOException {
    delegate.reset();
  }

  @Override
  public void close() throws IOException {
    delegate.close();
  }
}
