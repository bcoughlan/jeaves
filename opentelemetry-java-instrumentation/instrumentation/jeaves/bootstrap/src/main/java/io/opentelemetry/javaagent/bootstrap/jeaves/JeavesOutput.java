package io.opentelemetry.javaagent.bootstrap.jeaves;

import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.annotation.Nullable;

/** Appends recorded exchanges to the configured YAML file. */
final class JeavesOutput {

  private static final Logger logger = Logger.getLogger(JeavesOutput.class.getName());

  @Nullable private static Writer writer;
  private static boolean failed;

  static synchronized void write(String entry) {
    if (failed) {
      return;
    }
    try {
      if (writer == null) {
        String file = JeavesConfig.OUTPUT_FILE;
        if (file == null) {
          failed = true;
          return;
        }
        writer =
            new OutputStreamWriter(
                new FileOutputStream(file, JeavesConfig.APPEND), StandardCharsets.UTF_8);
        logger.info("Jeaves is recording traffic to " + file);
      }
      writer.write(entry);
      writer.flush();
    } catch (IOException | RuntimeException e) {
      failed = true;
      logger.log(Level.WARNING, "Jeaves failed to write recording", e);
    }
  }

  private JeavesOutput() {}
}
