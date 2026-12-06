package io.opentelemetry.javaagent.bootstrap.jeaves;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import javax.annotation.Nullable;

/**
 * A database call made while handling an inbound request: the statement, its parameters and its
 * outcome (result set rows, update count or error).
 *
 * <p>Values are expected to already be converted to {@link String}, {@link Number}, {@link
 * Boolean} or {@code null} by the JDBC instrumentation.
 */
public final class DbStep extends Step {

  private final List<String> sql = new ArrayList<>();
  @Nullable private List<Object> parameters;
  private final List<List<Object>> batchParameters = new ArrayList<>();
  @Nullable private List<String> columns;
  private final List<List<Object>> rows = new ArrayList<>();
  private boolean rowsTruncated;
  private boolean resultSet;
  @Nullable private Object updateCount;
  private boolean executed;
  @Nullable private String error;

  DbStep() {}

  @Override
  public String type() {
    return "db";
  }

  public synchronized void addSql(@Nullable String statement) {
    if (statement != null) {
      sql.add(statement);
    }
  }

  public synchronized void setParameters(@Nullable List<Object> parameters) {
    this.parameters = parameters;
  }

  public synchronized void addBatchParameters(List<Object> parameters) {
    batchParameters.add(parameters);
  }

  /** Marks that the statement produced a result set; rows are added as the app iterates it. */
  public synchronized void setColumns(List<String> columns) {
    this.resultSet = true;
    this.columns = columns;
  }

  public synchronized boolean hasColumns() {
    return columns != null;
  }

  /** Adds a row; returns false when the row limit has been reached. */
  public synchronized boolean addRow(List<Object> row) {
    if (rows.size() >= JeavesConfig.MAX_RESULT_SET_ROWS) {
      rowsTruncated = true;
      return false;
    }
    rows.add(row);
    return true;
  }

  public synchronized void setResultSet() {
    this.resultSet = true;
  }

  /** The value returned by executeUpdate/executeBatch, or the boolean returned by execute. */
  public synchronized void setResult(@Nullable Object result) {
    executed = true;
    if (result instanceof Number || result instanceof int[] || result instanceof long[]) {
      updateCount = result;
    }
  }

  public synchronized void setError(@Nullable Throwable throwable) {
    if (throwable != null) {
      error = throwable.getClass().getName() + ": " + throwable.getMessage();
    }
  }

  @Override
  public synchronized String renderRequest() {
    StringBuilder sb = new StringBuilder();
    sb.append(String.join(";\n", sql));
    if (parameters != null && !parameters.isEmpty()) {
      sb.append("\nparameters: ");
      Json.append(sb, parameters);
    }
    if (!batchParameters.isEmpty()) {
      sb.append("\nbatch parameters:");
      for (List<Object> params : batchParameters) {
        sb.append("\n");
        Json.append(sb, params);
      }
    }
    return sb.toString();
  }

  @Override
  public synchronized String renderResponse() {
    if (error != null) {
      return "error: " + error;
    }
    StringBuilder sb = new StringBuilder();
    if (resultSet) {
      sb.append("columns: ");
      Json.append(sb, columns == null ? Collections.emptyList() : columns);
      for (List<Object> row : rows) {
        sb.append('\n');
        Json.append(sb, row);
      }
      sb.append("\n(").append(rows.size()).append(rows.size() == 1 ? " row" : " rows");
      if (rowsTruncated) {
        sb.append(", truncated");
      }
      sb.append(')');
      return sb.toString();
    }
    if (updateCount instanceof int[]) {
      List<Object> counts = new ArrayList<>();
      for (int c : (int[]) updateCount) {
        counts.add(c);
      }
      sb.append("updated rows: ");
      Json.append(sb, counts);
    } else if (updateCount instanceof long[]) {
      List<Object> counts = new ArrayList<>();
      for (long c : (long[]) updateCount) {
        counts.add(c);
      }
      sb.append("updated rows: ");
      Json.append(sb, counts);
    } else if (updateCount != null) {
      sb.append("updated rows: ").append(updateCount);
    } else if (executed) {
      sb.append("executed");
    }
    return sb.toString();
  }
}
