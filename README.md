# jeaves

Record &amp; Replay Java testing.

Jeaves records real traffic of a running Java service into a YAML file: every inbound HTTP
request, the response it got, and every outbound HTTP call and database query made while handling
it. The dump is meant to be handed to a coding agent so it can write
[characterization tests](https://en.wikipedia.org/wiki/Characterization_test) that pin down the
current behaviour of the service.

Jeaves is built on a vendored copy of the
[OpenTelemetry Java instrumentation agent](https://github.com/open-telemetry/opentelemetry-java-instrumentation)
(in [`opentelemetry-java-instrumentation/`](opentelemetry-java-instrumentation), copied from
upstream `main` at `df0461b5a730f25761944a7e2f2dc2edf3ef64d2`). The agent already knows where
requests start and end, propagates context across threads and hooks every common HTTP and JDBC
library; Jeaves extends those instrumentations to also capture headers, bodies, query parameters
and result sets.

## Output format

The output file is a YAML list with one entry per inbound request, written when the response is
complete. This is a real entry, recorded from a test app (an embedded Tomcat calling H2 and
itself over HTTP):

```yaml
- request: |
    POST /orders?source=test HTTP/1.1
    connection: Upgrade, HTTP2-Settings
    content-length: 29
    host: localhost:18080
    http2-settings: AAEAAEAAAAIAAAAAAAMAAAAAAAQBAAAAAAUAAEAAAAYABgAA
    upgrade: h2c
    user-agent: Java-http-client/25.0.5.1
    authorization: <redacted>
    content-type: application/json

    {"item": "widget",
     "qty": 2}
  response: |
    HTTP/1.1 201
    Location: /orders/1
    Content-Type: application/json;charset=ISO-8859-1

    {"id":1,
     "downstream":{"echo":"POST order 1"},
     "received":{"item": "widget", "qty": 2}}
  steps:
    - type: db
      request: |-
        INSERT INTO orders(user_id, item, qty) VALUES (?, ?, ?)
        parameters: [1, "widget", null]
      response: "updated rows: 1"
    - type: db
      request: |-
        SELECT id, name, email FROM users WHERE id = ? OR name = ?
        parameters: [2, "alice"]
      response: |-
        columns: ["ID", "NAME", "EMAIL"]
        [1, "alice", "alice@example.com"]
        [2, "bob", null]
        (2 rows)
    - type: http
      request: |-
        POST http://localhost:18080/downstream?via=jdk HTTP/1.1
        Content-Type: text/plain

        order 1
      response: |-
        HTTP/1.1 200
        content-length: 23
        content-type: application/json
        date: Sun, 06 Dec 2026 19:03:35 GMT

        {"echo":"POST order 1"}
```

* `request` / `response` are the raw-looking HTTP messages: start line, headers, a blank line and
  the body. Inbound requests use the request target as received (`/path?query`), outbound requests
  use the full URL.
* `steps` are in the order they were started. `type` is `http` or `db`.
* For `db` steps the request is the SQL (several statements joined with `;` for a JDBC batch)
  followed by `parameters:` (a JSON array, 1st parameter first) or `batch parameters:` (one JSON
  array per batch entry). The response is one of:
  * `columns: [...]`, one JSON array per row the application iterated, and `(N rows)`;
  * `updated rows: N` (or a JSON array for batches);
  * `executed` when `execute()` returned no update count and no result set was read;
  * `error: <exception class>: <message>`.
* Bodies are decoded with the charset of the `Content-Type` (UTF-8 by default). Binary bodies are
  written as `<binary body, base64>` followed by base64. Bodies larger than the limit end with
  `<truncated: captured N of M>`.
* A request that failed without a response (connection refused, timeout, ...) has
  `error: <exception>` as its response.
* Strings are written as YAML literal blocks (`|`) when they span several lines, otherwise as
  double quoted strings, so the file can be loaded by any YAML parser.

## Building

Requires JDK 25 to build (the agent itself runs on Java 8+).

```bash
cd opentelemetry-java-instrumentation
```

```bash
./gradlew :javaagent:assemble
```

The agent is `opentelemetry-java-instrumentation/javaagent/build/libs/opentelemetry-javaagent-<version>.jar`.

## Recording

Recording is switched on by giving an output file. The settings below turn off exporting
telemetry, which is not needed for recording:

```bash
java -javaagent:/path/to/opentelemetry-javaagent.jar \
  -Dotel.instrumentation.jeaves.output-file=recording.yaml \
  -Dotel.traces.exporter=none -Dotel.metrics.exporter=none -Dotel.logs.exporter=none \
  -jar my-service.jar
```

Every option can also be given as an environment variable, e.g.
`OTEL_INSTRUMENTATION_JEAVES_OUTPUT_FILE=recording.yaml`.

| System property | Default | Description |
| --- | --- | --- |
| `otel.instrumentation.jeaves.output-file` | (unset, recording off) | File the recording is written to. |
| `otel.instrumentation.jeaves.append` | `false` | Append to the file instead of truncating it when the JVM starts. |
| `otel.instrumentation.jeaves.max-body-size` | `1048576` | Maximum bytes (or characters) captured per HTTP body. |
| `otel.instrumentation.jeaves.capture-result-sets` | `true` | Capture JDBC result set rows. |
| `otel.instrumentation.jeaves.max-result-set-rows` | `1000` | Maximum rows captured per result set. |
| `otel.instrumentation.jeaves.redacted-headers` | `authorization,proxy-authorization,cookie,set-cookie` | Comma separated header names whose values are written as `<redacted>`. Set to an empty string to record everything. |
| `otel.instrumentation.jeaves.excluded-headers` | `traceparent,tracestate,baggage` | Comma separated header names left out of the recording. The default drops the trace context headers the agent itself adds. |
| `otel.instrumentation.jeaves.record-unsampled` | `false` | Record requests even when the OpenTelemetry sampler dropped their trace (see below). |

### Recording a percentage of requests

Jeaves only records requests whose trace is **sampled** by the OpenTelemetry agent, so the
percentage is selected with the agent's standard sampler settings
([docs](https://opentelemetry.io/docs/languages/java/configuration/#sampler)):

```bash
-Dotel.traces.sampler=traceidratio -Dotel.traces.sampler.arg=0.1
```

records about 10% of the inbound requests. The decision is made once per request, and the steps
of a recorded request are always recorded with it.

* `traceidratio` samples each request independently. The default sampler,
  `parentbased_always_on`, records everything, and the parent based samplers
  (`parentbased_traceidratio`) follow the decision of the caller when the request carries a
  `traceparent` header, which is usually not what you want for a recording.
* The sampler works the same with `otel.traces.exporter=none`.
* `-Dotel.instrumentation.jeaves.record-unsampled=true` records every request whatever the
  sampler decides.

## Demo

[`demo/`](demo) contains the test app used to produce the example above: an embedded Tomcat with
servlets that read and write bodies in different ways, use JDBC (H2) and call a "downstream"
endpoint with every supported HTTP client. After building the agent:

```bash
demo/run.sh
```

It writes `demo/build/recording.yaml`. Pass `-Drequests=N` style JVM options through
`JAVA_OPTS`, e.g. `JAVA_OPTS="-Drequests=20 -Dotel.traces.sampler=traceidratio -Dotel.traces.sampler.arg=0.25" demo/run.sh`
to see sampling at work.

## What is captured

| | Library | Notes |
| --- | --- | --- |
| Inbound HTTP | Servlet 3.0+ (`javax.servlet`) and 5.0+ (`jakarta.servlet`): Tomcat, Jetty, Undertow, Spring MVC / Spring Boot, ... | Bodies are captured as the application reads/writes them through `getInputStream`/`getReader`/`getOutputStream`/`getWriter`. Form posts consumed by the container through `getParameter` are reconstructed from the parameters. Async requests are written when they complete. |
| Outbound HTTP | `java.net.http.HttpClient` | Response bodies always. Request bodies when the body publisher can be read twice (`BodyPublishers.ofString/ofByteArray/ofFile/noBody`). |
| | OkHttp 3.x / 4.x | Recorded as the application sees the call (after redirects). Response bodies are peeked (up to 1 MiB) without consuming them. |
| | Apache HttpClient 4.x and 5.x (classic) | Recorded per request sent on the wire, so redirects and retries are separate steps. |
| | `HttpURLConnection` (and everything built on it, e.g. Spring's `RestTemplate` default) | |
| Database | JDBC (any driver, connection pools) | SQL, parameters of prepared statements (including batches), update counts, errors and the rows the application iterated (`ResultSet.next()`). LOB/streamed columns are written as `<blob>`, `<clob>`, ... |

Only steps made while handling a recorded inbound request are recorded; work done outside a
request (startup, scheduled jobs) is not. Because the agent propagates the request context to
executors, CompletableFutures and so on, work handed to other threads is still attributed to its
request.

### Limitations

* Only what the application actually reads is captured: a request body the application never
  reads is not in the recording.
* Inbound HTTP is only recorded for servlet containers. Reactive servers (WebFlux/Netty, Vert.x,
  ...) are not covered yet, nor are reactive/async HTTP clients (Apache async client, Reactor
  Netty, ...).
* When an exception escapes the servlet, the response is recorded as a `500` with the exception,
  without the error page the container renders afterwards.
* To capture result sets, Jeaves reads every column of each row with `getObject()` when
  `next()` returns. Some drivers in streaming modes only allow columns to be read once; disable
  `capture-result-sets` if that is a problem.

## How it is implemented

All Jeaves code is in the vendored agent:

* [`instrumentation/jeaves/bootstrap`](opentelemetry-java-instrumentation/instrumentation/jeaves/bootstrap)
  (package `io.opentelemetry.javaagent.bootstrap.jeaves`) is the core, loaded in the boot class
  loader so that it is shared by all instrumentations: configuration, the `Exchange`
  (an inbound request, stored in the OpenTelemetry `Context`), `HttpStep`/`DbStep`, body capture
  and the YAML writer.
* Inbound HTTP: `ServletHelper` starts an exchange on the outermost servlet/filter call of a
  sampled request (whatever instrumentation created the server span) and finishes it when that
  call returns or the async request completes
  ([`servlet-common/.../jeaves`](opentelemetry-java-instrumentation/instrumentation/servlet/servlet-common/javaagent/src/main/java/io/opentelemetry/javaagent/instrumentation/servlet/common/jeaves)).
* Outbound HTTP: `Jeaves*` classes added to the `java-http-client`, `okhttp-3.0`,
  `apache-httpclient-4.0`, `apache-httpclient-5.0` and `http-url-connection` instrumentations.
* JDBC: `JdbcAdviceScope` creates a step for each statement execution, `JeavesJdbc` tracks
  parameters and `JeavesResultSetInstrumentation` captures rows.

Everything is a no-op unless an output file is configured.
