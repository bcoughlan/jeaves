package io.opentelemetry.javaagent.bootstrap.jeaves;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.snakeyaml.engine.v2.api.Load;
import org.snakeyaml.engine.v2.api.LoadSettings;

class RecordingFormatTest {

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "http",
        "true",
        "simple line",
        "key: value # not a comment",
        "line 1\nline 2",
        "line 1\nline 2\n",
        "line 1\nline 2\n\n\n",
        "  indented first line\nsecond",
        "\nstarts with newline",
        "trailing spaces \nline   ",
        "crlf\r\nline",
        "tab\tseparated\nvalues",
        "control \u0001 char\nline",
        "unicode é中😀\nline",
        "- looks like a list\n- item",
        "{\"json\": [1, 2]}\n",
        "# hash\n---\n...",
      })
  void valuesRoundTrip(String value) {
    StringBuilder sb = new StringBuilder();
    Yaml.appendField(sb, "- ", "request", value);
    Yaml.appendField(sb, "  ", "response", value);
    sb.append("  steps:\n");
    Yaml.appendField(sb, "    - ", "type", "db");
    Yaml.appendField(sb, "      ", "request", value);

    List<?> parsed = (List<?>) new Load(LoadSettings.builder().build()).loadFromString(sb.toString());
    Map<?, ?> entry = (Map<?, ?>) parsed.get(0);
    assertThat(entry.get("request")).isEqualTo(value);
    assertThat(entry.get("response")).isEqualTo(value);
    Map<?, ?> step = (Map<?, ?>) ((List<?>) entry.get("steps")).get(0);
    assertThat(step.get("type")).isEqualTo("db");
    assertThat(step.get("request")).isEqualTo(value);
  }

  @Test
  void literalBlockForMultilineText() {
    StringBuilder sb = new StringBuilder();
    Yaml.appendField(sb, "  ", "response", "HTTP/1.1 200\n\nbody");
    assertThat(sb.toString()).isEqualTo("  response: |-\n    HTTP/1.1 200\n\n    body\n");
  }

  @Test
  void httpMessage() {
    HttpMessage message = new HttpMessage();
    message.setStartLine("POST /orders HTTP/1.1");
    message.addHeader("Content-Type", "application/json; charset=UTF-8");
    message.addHeader("Authorization", "Bearer secret");
    message.addHeader("traceparent", "00-abc-def-01");
    message.body().write("{\"a\": \"é\"}".getBytes(StandardCharsets.UTF_8));
    assertThat(message.render())
        .isEqualTo(
            "POST /orders HTTP/1.1\n"
                + "Content-Type: application/json; charset=UTF-8\n"
                + "Authorization: <redacted>\n"
                + "\n"
                + "{\"a\": \"é\"}");
  }

  @Test
  void httpMessageWithoutBody() {
    HttpMessage message = new HttpMessage();
    message.setStartLine("HTTP/1.1 204");
    message.addHeader("X-A", "1");
    assertThat(message.render()).isEqualTo("HTTP/1.1 204\nX-A: 1");
  }

  @Test
  void binaryBody() {
    HttpMessage message = new HttpMessage();
    message.setStartLine("HTTP/1.1 200");
    message.addHeader("Content-Type", "application/octet-stream");
    message.body().write(new byte[] {0, 1, 2, (byte) 0xff});
    assertThat(message.render())
        .isEqualTo(
            "HTTP/1.1 200\nContent-Type: application/octet-stream\n\n"
                + "<binary body, base64>\nAAEC/w==");
  }

  @Test
  void charBody() {
    BodyCapture capture = new BodyCapture();
    capture.writeChars("hello ", 0, 6);
    capture.writeChar('w');
    capture.writeChars(new char[] {'o', 'r', 'l', 'd'}, 0, 4);
    assertThat(capture.render(null)).isEqualTo("hello world");
  }

  @Test
  void queryStep() {
    DbStep step = new DbStep();
    step.addSql("SELECT id, name FROM users WHERE id = ? OR name = ?");
    step.setParameters(Arrays.asList(1, "o'\"brien"));
    step.setColumns(Arrays.asList("ID", "NAME"));
    step.addRow(Arrays.asList(1, "alice"));
    step.addRow(Arrays.asList(2, null));
    assertThat(step.renderRequest())
        .isEqualTo(
            "SELECT id, name FROM users WHERE id = ? OR name = ?\n"
                + "parameters: [1, \"o'\\\"brien\"]");
    assertThat(step.renderResponse())
        .isEqualTo("columns: [\"ID\", \"NAME\"]\n[1, \"alice\"]\n[2, null]\n(2 rows)");
  }

  @Test
  void updateSteps() {
    DbStep update = new DbStep();
    update.addSql("UPDATE t SET a = 1");
    update.setResult(3);
    assertThat(update.renderResponse()).isEqualTo("updated rows: 3");

    DbStep batch = new DbStep();
    batch.addSql("INSERT INTO t VALUES (?)");
    batch.addBatchParameters(Arrays.asList(1));
    batch.addBatchParameters(Arrays.asList(2));
    batch.setResult(new int[] {1, 1});
    assertThat(batch.renderRequest())
        .isEqualTo("INSERT INTO t VALUES (?)\nbatch parameters:\n[1]\n[2]");
    assertThat(batch.renderResponse()).isEqualTo("updated rows: [1, 1]");

    DbStep failed = new DbStep();
    failed.addSql("SELECT * FROM missing");
    failed.setError(new IllegalStateException("no such table"));
    assertThat(failed.renderResponse())
        .isEqualTo("error: java.lang.IllegalStateException: no such table");
  }
}
