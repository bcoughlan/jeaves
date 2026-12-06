package io.opentelemetry.javaagent.instrumentation.jdbc;

import io.opentelemetry.instrumentation.api.internal.cache.Cache;
import io.opentelemetry.instrumentation.jdbc.internal.JdbcData;
import io.opentelemetry.javaagent.bootstrap.jeaves.DbStep;
import io.opentelemetry.javaagent.bootstrap.jeaves.Jeaves;
import io.opentelemetry.javaagent.bootstrap.jeaves.JeavesConfig;
import java.io.InputStream;
import java.io.Reader;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Array;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.annotation.Nullable;

/** Records JDBC statements, their parameters and their results for Jeaves. */
public final class JeavesJdbc {

  private static final Cache<Statement, Map<Integer, Object>> parameters = Cache.weak();
  private static final Cache<Statement, List<List<Object>>> batches = Cache.weak();
  private static final Cache<Statement, DbStep> lastStep = Cache.weak();
  private static final Cache<ResultSet, ResultSetCapture> resultSets = Cache.weak();

  private static final int MAX_BINARY_BYTES = 256;

  // ---- prepared statement parameters ----

  public static void setParameter(Statement statement, int index, @Nullable Object value) {
    if (!Jeaves.isEnabled()) {
      return;
    }
    Map<Integer, Object> params = parameters.computeIfAbsent(statement, k -> new TreeMap<>());
    synchronized (params) {
      params.put(index, toValue(value));
    }
  }

  public static void clearParameters(Statement statement) {
    if (Jeaves.isEnabled()) {
      parameters.remove(statement);
    }
  }

  public static void addBatch(Statement statement) {
    if (!Jeaves.isEnabled()) {
      return;
    }
    List<List<Object>> batch = batches.computeIfAbsent(statement, k -> new ArrayList<>());
    synchronized (batch) {
      batch.add(currentParameters(statement));
    }
  }

  public static void clearBatch(Statement statement) {
    if (Jeaves.isEnabled()) {
      batches.remove(statement);
    }
  }

  private static List<Object> currentParameters(Statement statement) {
    Map<Integer, Object> params = parameters.get(statement);
    if (params == null) {
      return Collections.emptyList();
    }
    synchronized (params) {
      List<Object> result = new ArrayList<>();
      for (Map.Entry<Integer, Object> entry : params.entrySet()) {
        // JDBC parameters are 1-based; fill gaps (e.g. unsupported setters) with null
        while (result.size() < entry.getKey() - 1) {
          result.add(null);
        }
        result.add(entry.getValue());
      }
      return result;
    }
  }

  // ---- statement execution ----

  @Nullable
  public static DbStep startStatement(Statement statement, @Nullable String sql) {
    DbStep step = Jeaves.startDbStep();
    if (step != null) {
      step.addSql(sql);
    }
    return step;
  }

  @Nullable
  public static DbStep startPreparedStatement(PreparedStatement statement) {
    DbStep step = Jeaves.startDbStep();
    if (step != null) {
      step.addSql(JdbcData.PREPARED_STATEMENT.get(statement));
      step.setParameters(currentParameters(statement));
    }
    return step;
  }

  @Nullable
  public static DbStep startBatch(Statement statement) {
    DbStep step = Jeaves.startDbStep();
    if (step == null) {
      return null;
    }
    if (statement instanceof PreparedStatement) {
      step.addSql(JdbcData.PREPARED_STATEMENT.get((PreparedStatement) statement));
      List<List<Object>> batch = batches.get(statement);
      if (batch != null) {
        synchronized (batch) {
          for (List<Object> params : batch) {
            step.addBatchParameters(params);
          }
        }
      }
    } else {
      JdbcData.StatementBatchInfo batchInfo = JdbcData.getStatementBatchInfo(statement);
      if (batchInfo != null) {
        for (String sql : batchInfo.getQueryTexts()) {
          step.addSql(sql);
        }
      }
    }
    return step;
  }

  public static void end(
      DbStep step,
      @Nullable Statement statement,
      @Nullable Object result,
      @Nullable Throwable throwable) {
    if (throwable != null) {
      step.setError(throwable);
      return;
    }
    if (result instanceof ResultSet) {
      attachResultSet(step, (ResultSet) result);
    } else {
      step.setResult(result);
    }
    if (statement != null) {
      lastStep.put(statement, step);
    }
  }

  // ---- result sets ----

  /** {@code Statement.getResultSet()} returned the result set of the last execute call. */
  public static void onGetResultSet(Statement statement, @Nullable ResultSet resultSet) {
    if (!Jeaves.isEnabled() || resultSet == null) {
      return;
    }
    DbStep step = lastStep.get(statement);
    if (step != null && resultSets.get(resultSet) == null) {
      attachResultSet(step, resultSet);
    }
  }

  private static void attachResultSet(DbStep step, ResultSet resultSet) {
    step.setResultSet();
    if (!JeavesConfig.CAPTURE_RESULT_SETS) {
      return;
    }
    try {
      ResultSetMetaData metaData = resultSet.getMetaData();
      int count = metaData.getColumnCount();
      List<String> columns = new ArrayList<>(count);
      int[] types = new int[count];
      for (int i = 1; i <= count; i++) {
        String label = metaData.getColumnLabel(i);
        columns.add(label != null ? label : metaData.getColumnName(i));
        types[i - 1] = metaData.getColumnType(i);
      }
      step.setColumns(columns);
      resultSets.put(resultSet, new ResultSetCapture(step, types));
    } catch (SQLException | RuntimeException e) {
      // the driver can't describe the result set, rows won't be captured
    }
  }

  /** {@code ResultSet.next()} returned {@code hasRow}. */
  public static void onNext(ResultSet resultSet, boolean hasRow) {
    if (!Jeaves.isEnabled()) {
      return;
    }
    ResultSetCapture capture = resultSets.get(resultSet);
    if (capture == null) {
      return;
    }
    if (!hasRow) {
      resultSets.remove(resultSet);
      return;
    }
    List<Object> row = new ArrayList<>(capture.types.length);
    for (int i = 0; i < capture.types.length; i++) {
      row.add(readColumn(resultSet, i + 1, capture.types[i]));
    }
    if (!capture.step.addRow(row)) {
      // row limit reached, stop capturing this result set
      resultSets.remove(resultSet);
    }
  }

  @Nullable
  private static Object readColumn(ResultSet resultSet, int column, int type) {
    switch (type) {
      case Types.BLOB:
      case Types.CLOB:
      case Types.NCLOB:
      case Types.LONGVARBINARY:
      case Types.LONGVARCHAR:
      case Types.LONGNVARCHAR:
      case Types.SQLXML:
        // streamed types can usually only be read once, don't steal them from the application
        return "<" + typeName(type) + ">";
      default:
        break;
    }
    try {
      return toValue(resultSet.getObject(column));
    } catch (SQLException | RuntimeException e) {
      return "<unreadable: " + e.getClass().getSimpleName() + ">";
    }
  }

  private static String typeName(int type) {
    switch (type) {
      case Types.BLOB:
        return "blob";
      case Types.CLOB:
        return "clob";
      case Types.NCLOB:
        return "nclob";
      case Types.LONGVARBINARY:
        return "longvarbinary";
      case Types.LONGVARCHAR:
        return "longvarchar";
      case Types.LONGNVARCHAR:
        return "longnvarchar";
      default:
        return "sqlxml";
    }
  }

  /** Converts a JDBC value into something Jeaves can render: String, Number, Boolean or null. */
  @Nullable
  static Object toValue(@Nullable Object value) {
    if (value == null) {
      return null;
    }
    if (value instanceof Boolean
        || value instanceof Integer
        || value instanceof Long
        || value instanceof Short
        || value instanceof Byte
        || value instanceof BigDecimal
        || value instanceof BigInteger) {
      return value;
    }
    if (value instanceof Double || value instanceof Float) {
      double d = ((Number) value).doubleValue();
      return Double.isNaN(d) || Double.isInfinite(d) ? value.toString() : value;
    }
    if (value instanceof byte[]) {
      byte[] bytes = (byte[]) value;
      StringBuilder sb = new StringBuilder("0x");
      for (int i = 0; i < bytes.length && i < MAX_BINARY_BYTES; i++) {
        sb.append(Character.forDigit((bytes[i] >> 4) & 0xF, 16));
        sb.append(Character.forDigit(bytes[i] & 0xF, 16));
      }
      if (bytes.length > MAX_BINARY_BYTES) {
        sb.append("... (").append(bytes.length).append(" bytes)");
      }
      return sb.toString();
    }
    if (value instanceof Array) {
      try {
        Object array = ((Array) value).getArray();
        if (array instanceof Object[]) {
          List<Object> list = new ArrayList<>();
          for (Object item : (Object[]) array) {
            list.add(toValue(item));
          }
          return list.toString();
        }
      } catch (SQLException | RuntimeException e) {
        // fall through to toString
      }
    }
    if (value instanceof InputStream || value instanceof Reader) {
      return "<stream>";
    }
    return String.valueOf(value);
  }

  private static final class ResultSetCapture {
    final DbStep step;
    final int[] types;

    ResultSetCapture(DbStep step, int[] types) {
      this.step = step;
      this.types = types;
    }
  }

  private JeavesJdbc() {}
}
