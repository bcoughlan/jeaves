plugins {
  id("otel.javaagent-instrumentation")
}

muzzle {
  pass {
    coreJdk.set(true)
  }
}

otelJava {
  minJavaVersionSupported.set(JavaVersion.VERSION_11)
}

dependencies {
  implementation(project(":instrumentation:java-http-client:library"))
  bootstrap(project(":instrumentation:jeaves:bootstrap"))
  testImplementation(project(":instrumentation:java-http-client:testing"))
}
