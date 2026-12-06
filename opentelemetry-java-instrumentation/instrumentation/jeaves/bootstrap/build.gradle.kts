plugins {
  id("otel.javaagent-bootstrap")
}

// Jeaves record & replay capture core. Lives in the boot class loader so that the HTTP server,
// HTTP client and JDBC instrumentations (which are injected into many different application class
// loaders) all share one recorder, one set of in-flight exchanges and one output file.

dependencies {
  testImplementation("org.snakeyaml:snakeyaml-engine:2.7")
}
