package io.opentelemetry.javaagent.bootstrap.jeaves;

/** Something the application did while handling an inbound request: an HTTP call or a query. */
public abstract class Step {

  Step() {}

  /** The step type as written to the recording: {@code http} or {@code db}. */
  public abstract String type();

  public abstract String renderRequest();

  public abstract String renderResponse();
}
