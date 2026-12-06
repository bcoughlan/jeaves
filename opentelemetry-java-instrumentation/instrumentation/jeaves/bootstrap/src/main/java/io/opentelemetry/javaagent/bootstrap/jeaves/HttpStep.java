package io.opentelemetry.javaagent.bootstrap.jeaves;

/** An outbound HTTP request made while handling an inbound request. */
public final class HttpStep extends Step {

  private final HttpMessage request = new HttpMessage();
  private final HttpMessage response = new HttpMessage();

  HttpStep() {}

  public HttpMessage request() {
    return request;
  }

  public HttpMessage response() {
    return response;
  }

  @Override
  public String type() {
    return "http";
  }

  @Override
  public String renderRequest() {
    return request.render();
  }

  @Override
  public String renderResponse() {
    return response.render();
  }
}
