package io.opentelemetry.javaagent.bootstrap.jeaves;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;

/** An output stream that records the bytes written through it. */
public final class TeeOutputStream extends FilterOutputStream {

  private final BodyCapture capture;

  public TeeOutputStream(OutputStream out, BodyCapture capture) {
    super(out);
    this.capture = capture;
  }

  @Override
  public void write(int b) throws IOException {
    boolean outermost = Jeaves.enterIo();
    try {
      out.write(b);
      if (outermost) {
        capture.write(b);
      }
    } finally {
      Jeaves.exitIo();
    }
  }

  @Override
  public void write(byte[] b, int off, int len) throws IOException {
    boolean outermost = Jeaves.enterIo();
    try {
      out.write(b, off, len);
      if (outermost) {
        capture.write(b, off, len);
      }
    } finally {
      Jeaves.exitIo();
    }
  }
}
