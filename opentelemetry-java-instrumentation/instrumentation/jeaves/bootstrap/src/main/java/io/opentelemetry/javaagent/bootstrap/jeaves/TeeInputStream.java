package io.opentelemetry.javaagent.bootstrap.jeaves;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

/** An input stream that records the bytes read through it. */
public final class TeeInputStream extends FilterInputStream {

  private final BodyCapture capture;

  public TeeInputStream(InputStream in, BodyCapture capture) {
    super(in);
    this.capture = capture;
  }

  @Override
  public int read() throws IOException {
    boolean outermost = Jeaves.enterIo();
    try {
      int b = in.read();
      if (outermost && b >= 0) {
        capture.write(b);
      }
      return b;
    } finally {
      Jeaves.exitIo();
    }
  }

  @Override
  public int read(byte[] b, int off, int len) throws IOException {
    boolean outermost = Jeaves.enterIo();
    try {
      int n = in.read(b, off, len);
      if (outermost && n > 0) {
        capture.write(b, off, n);
      }
      return n;
    } finally {
      Jeaves.exitIo();
    }
  }

  @Override
  public boolean markSupported() {
    // replaying marked data would capture it twice
    return false;
  }
}
