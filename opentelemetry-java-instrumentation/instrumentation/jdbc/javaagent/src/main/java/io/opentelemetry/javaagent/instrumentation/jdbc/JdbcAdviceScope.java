/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.javaagent.instrumentation.jdbc;

import static io.opentelemetry.javaagent.instrumentation.jdbc.JdbcSingletons.statementInstrumenter;
import static java.util.Collections.emptyList;

import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.instrumentation.jdbc.internal.DbRequest;
import io.opentelemetry.instrumentation.jdbc.internal.JdbcData;
import io.opentelemetry.javaagent.bootstrap.CallDepth;
import io.opentelemetry.javaagent.bootstrap.jeaves.DbStep;
import io.opentelemetry.javaagent.bootstrap.jeaves.Jeaves;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.Map;
import java.util.function.Supplier;
import javax.annotation.Nullable;

public class JdbcAdviceScope {
  private final CallDepth callDepth;
  @Nullable private final DbRequest request;
  @Nullable private final Context context;
  @Nullable private final Scope scope;
  @Nullable private final DbStep jeavesStep;

  private JdbcAdviceScope(
      CallDepth callDepth,
      @Nullable DbRequest request,
      @Nullable Context context,
      @Nullable Scope scope,
      @Nullable DbStep jeavesStep) {
    this.callDepth = callDepth;
    this.request = request;
    this.context = context;
    this.scope = scope;
    this.jeavesStep = jeavesStep;
  }

  public static JdbcAdviceScope startBatch(CallDepth callDepth, Statement statement) {
    return start(
        callDepth, () -> createBatchRequest(statement), () -> JeavesJdbc.startBatch(statement));
  }

  public static JdbcAdviceScope startStatement(
      CallDepth callDepth, String sql, Statement statement) {
    return start(
        callDepth,
        () -> DbRequest.create(statement, sql),
        () -> JeavesJdbc.startStatement(statement, sql));
  }

  public static JdbcAdviceScope startPreparedStatement(
      CallDepth callDepth, PreparedStatement preparedStatement) {
    return start(
        callDepth,
        () -> DbRequest.create(preparedStatement, JdbcData.getParameters(preparedStatement)),
        () -> JeavesJdbc.startPreparedStatement(preparedStatement));
  }

  private static JdbcAdviceScope start(
      CallDepth callDepth,
      Supplier<DbRequest> requestSupplier,
      Supplier<DbStep> jeavesStepSupplier) {
    // Connection#getMetaData() may execute a Statement or PreparedStatement to retrieve DB info
    // this happens before the DB CLIENT span is started (and put in the current context), so this
    // instrumentation runs again and the shouldStartSpan() check always returns true - and so on
    // until we get a StackOverflowError
    // using CallDepth prevents this, because this check happens before Connection#getMetadata()
    // is called - the first recursive Statement call is just skipped and we do not create a span
    // for it
    if (callDepth.getAndIncrement() > 0) {
      return new JdbcAdviceScope(callDepth, null, null, null, null);
    }

    DbStep jeavesStep = Jeaves.isEnabled() ? jeavesStepSupplier.get() : null;
    Context parentContext = Context.current();
    DbRequest request = requestSupplier.get();
    if (request == null || !statementInstrumenter().shouldStart(parentContext, request)) {
      return new JdbcAdviceScope(callDepth, null, null, null, jeavesStep);
    }

    Context context = statementInstrumenter().start(parentContext, request);
    return new JdbcAdviceScope(callDepth, request, context, context.makeCurrent(), jeavesStep);
  }

  @Nullable
  private static DbRequest createBatchRequest(Statement statement) {
    if (statement instanceof PreparedStatement) {
      String sql = JdbcData.PREPARED_STATEMENT.get((PreparedStatement) statement);
      if (sql == null) {
        return null;
      }
      Long batchSize = JdbcData.getPreparedStatementBatchSize((PreparedStatement) statement);
      Map<String, String> parameters = JdbcData.getParameters((PreparedStatement) statement);
      return DbRequest.create(statement, sql, batchSize != null ? batchSize : 0L, parameters, true);
    } else {
      JdbcData.StatementBatchInfo batchInfo = JdbcData.getStatementBatchInfo(statement);
      if (batchInfo == null) {
        return DbRequest.create(statement, emptyList(), 0L, false);
      } else {
        return DbRequest.create(
            statement, batchInfo.getQueryTexts(), batchInfo.getBatchSize(), false);
      }
    }
  }

  public void end(@Nullable Throwable throwable) {
    end(throwable, null, null);
  }

  public void end(
      @Nullable Throwable throwable, @Nullable Statement statement, @Nullable Object result) {
    if (callDepth.decrementAndGet() > 0) {
      return;
    }
    if (jeavesStep != null) {
      JeavesJdbc.end(jeavesStep, statement, result, throwable);
    }
    if (scope == null) {
      return;
    }
    scope.close();
    statementInstrumenter().end(context, request, null, throwable);
  }
}
