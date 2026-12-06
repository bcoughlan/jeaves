// Jeaves demo: a small servlet app exercising inbound HTTP, JDBC and every supported HTTP client.
// Run it with ./run.sh after building the agent.
import jakarta.servlet.AsyncContext;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;

public class App {
  static final int PORT = 18080;
  static final String BASE = "http://localhost:" + PORT;
  static final String DB = "jdbc:h2:mem:test;DB_CLOSE_DELAY=-1";

  static Connection db() throws SQLException {
    return DriverManager.getConnection(DB, "sa", "");
  }

  static String readAll(InputStream in) throws IOException {
    return new String(in.readAllBytes(), StandardCharsets.UTF_8);
  }

  public static void main(String[] args) throws Exception {
    try (Connection c = db(); Statement s = c.createStatement()) {
      s.execute("CREATE TABLE users(id INT PRIMARY KEY, name VARCHAR(50), email VARCHAR(100))");
      s.execute("CREATE TABLE orders(id INT AUTO_INCREMENT PRIMARY KEY, user_id INT, item VARCHAR(50), qty INT)");
      s.executeUpdate("INSERT INTO users VALUES (1, 'alice', 'alice@example.com'), (2, 'bob', NULL)");
    }

    Tomcat tomcat = new Tomcat();
    tomcat.setPort(PORT);
    tomcat.setBaseDir(new File("tomcat").getAbsolutePath());
    tomcat.getConnector();
    Context ctx = tomcat.addContext("", new File(".").getAbsolutePath());

    // downstream "remote" service, echoes the request
    Tomcat.addServlet(ctx, "downstream", new HttpServlet() {
      @Override
      protected void service(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String body = readAll(req.getInputStream());
        resp.setContentType("application/json");
        resp.getOutputStream().write(("{\"echo\":\"" + req.getMethod() + " " + body.replace("\"", "'") + "\"}").getBytes(StandardCharsets.UTF_8));
      }
    });
    ctx.addServletMappingDecoded("/downstream", "downstream");

    // POST /orders: JSON in via reader, prepared statements, JDK HttpClient out, JSON out via writer
    Tomcat.addServlet(ctx, "orders", new HttpServlet() {
      @Override
      protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String body;
        try (BufferedReader r = req.getReader()) {
          StringBuilder sb = new StringBuilder();
          String line;
          while ((line = r.readLine()) != null) sb.append(line);
          body = sb.toString();
        }
        int id;
        try (Connection c = db()) {
          try (PreparedStatement ps = c.prepareStatement(
              "INSERT INTO orders(user_id, item, qty) VALUES (?, ?, ?)", Statement.RETURN_GENERATED_KEYS)) {
            ps.setInt(1, 1);
            ps.setString(2, "widget");
            ps.setNull(3, Types.INTEGER);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) { keys.next(); id = keys.getInt(1); }
          }
          try (PreparedStatement ps = c.prepareStatement("SELECT id, name, email FROM users WHERE id = ? OR name = ?")) {
            ps.setInt(1, 2);
            ps.setString(2, "alice");
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) { rs.getString("name"); } }
          }
        } catch (SQLException e) { throw new IOException(e); }
        try {
          HttpResponse<String> r = HttpClient.newHttpClient().send(
              HttpRequest.newBuilder(URI.create(BASE + "/downstream?via=jdk"))
                  .header("Content-Type", "text/plain")
                  .POST(HttpRequest.BodyPublishers.ofString("order " + id)).build(),
              HttpResponse.BodyHandlers.ofString());
          resp.setStatus(201);
          resp.setContentType("application/json");
          resp.setHeader("Location", "/orders/" + id);
          PrintWriter w = resp.getWriter();
          w.print("{\"id\":" + id + ",\n \"downstream\":" + r.body() + ",\n \"received\":" + body + "}");
          w.println();
        } catch (InterruptedException e) { throw new IOException(e); }
      }
    });
    ctx.addServletMappingDecoded("/orders", "orders");

    // GET /users: plain statement + batch, OkHttp, Apache 4, Apache 5, HttpURLConnection, bytes out
    Tomcat.addServlet(ctx, "users", new HttpServlet() {
      @Override
      protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        StringBuilder out = new StringBuilder();
        try (Connection c = db(); Statement s = c.createStatement()) {
          try (ResultSet rs = s.executeQuery("SELECT * FROM users ORDER BY id")) {
            while (rs.next()) out.append(rs.getString(2)).append(',');
          }
          s.execute("SELECT COUNT(*) AS n FROM orders");
          try (ResultSet rs = s.getResultSet()) { rs.next(); }
          s.addBatch("UPDATE users SET email = 'x@y' WHERE id = 2");
          s.addBatch("UPDATE users SET email = 'alice@example.com' WHERE id = 1");
          s.executeBatch();
          try (PreparedStatement ps = c.prepareStatement("INSERT INTO orders(user_id, item, qty) VALUES (?, ?, ?)")) {
            for (int i = 0; i < 2; i++) { ps.setInt(1, 2); ps.setString(2, "gizmo" + i); ps.setInt(3, i); ps.addBatch(); }
            ps.executeBatch();
          }
          try { s.executeQuery("SELECT * FROM no_such_table"); } catch (SQLException expected) {}
        } catch (SQLException e) { throw new IOException(e); }

        // OkHttp
        okhttp3.OkHttpClient ok = new okhttp3.OkHttpClient();
        try (okhttp3.Response r = ok.newCall(new okhttp3.Request.Builder().url(BASE + "/downstream?via=okhttp")
            .post(okhttp3.RequestBody.create(okhttp3.MediaType.get("application/json"), "{\"ok\":1}")).build()).execute()) {
          out.append(r.body().string()).append('\n');
        }
        // Apache 4
        try (org.apache.http.impl.client.CloseableHttpClient h = org.apache.http.impl.client.HttpClients.createDefault()) {
          org.apache.http.client.methods.HttpPost post = new org.apache.http.client.methods.HttpPost(BASE + "/downstream?via=apache4");
          post.setEntity(new org.apache.http.entity.StringEntity("apache four", "UTF-8"));
          out.append((String) h.execute(post, r -> org.apache.http.util.EntityUtils.toString(r.getEntity()))).append('\n');
        }
        // Apache 5
        try (org.apache.hc.client5.http.impl.classic.CloseableHttpClient h = org.apache.hc.client5.http.impl.classic.HttpClients.createDefault()) {
          org.apache.hc.client5.http.classic.methods.HttpPost post = new org.apache.hc.client5.http.classic.methods.HttpPost(BASE + "/downstream?via=apache5");
          post.setEntity(new org.apache.hc.core5.http.io.entity.StringEntity("apache five"));
          try (org.apache.hc.core5.http.ClassicHttpResponse r = h.executeOpen(null, post, null)) {
            out.append(org.apache.hc.core5.http.io.entity.EntityUtils.toString(r.getEntity())).append('\n');
          } catch (org.apache.hc.core5.http.ParseException e) { throw new IOException(e); }
        }
        // HttpURLConnection
        HttpURLConnection conn = (HttpURLConnection) new URL(BASE + "/downstream?via=urlconnection").openConnection();
        conn.setDoOutput(true);
        conn.setRequestProperty("X-Custom", "yes");
        try (OutputStream o = conn.getOutputStream()) { o.write("url connection".getBytes(StandardCharsets.UTF_8)); }
        out.append(conn.getResponseCode()).append(' ').append(readAll(conn.getInputStream())).append('\n');
        // connection refused
        try { new URL("http://localhost:1/nothing").openStream().close(); } catch (IOException expected) {}

        resp.setContentType("text/plain;charset=UTF-8");
        resp.getOutputStream().write(out.toString().getBytes(StandardCharsets.UTF_8));
      }
    });
    ctx.addServletMappingDecoded("/users", "users");

    // async servlet
    jakarta.servlet.http.HttpServlet async = new HttpServlet() {
      @Override
      protected void doGet(HttpServletRequest req, HttpServletResponse resp) {
        AsyncContext ac = req.startAsync();
        ac.start(() -> {
          try (Connection c = db(); PreparedStatement ps = c.prepareStatement("SELECT name FROM users WHERE id = ?")) {
            ps.setLong(1, 1L);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); }
            ac.getResponse().setContentType("text/plain");
            ac.getResponse().getWriter().write("async done");
          } catch (Exception e) { throw new RuntimeException(e); }
          ac.complete();
        });
      }
    };
    org.apache.catalina.Wrapper w = Tomcat.addServlet(ctx, "async", async);
    w.setAsyncSupported(true);
    ctx.addServletMappingDecoded("/async", "async");

    Tomcat.addServlet(ctx, "form", new HttpServlet() {
      @Override
      protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        resp.getWriter().write("hello " + req.getParameter("name") + " " + req.getParameter("q"));
      }
    });
    ctx.addServletMappingDecoded("/form", "form");

    Tomcat.addServlet(ctx, "boom", new HttpServlet() {
      @Override
      protected void doGet(HttpServletRequest req, HttpServletResponse resp) {
        throw new IllegalStateException("kaboom");
      }
    });
    ctx.addServletMappingDecoded("/boom", "boom");

    Tomcat.addServlet(ctx, "binary", new HttpServlet() {
      @Override
      protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        resp.setContentType("application/octet-stream");
        byte[] b = new byte[40];
        for (int i = 0; i < b.length; i++) b[i] = (byte) i;
        resp.getOutputStream().write(b);
      }
    });
    ctx.addServletMappingDecoded("/binary", "binary");

    tomcat.start();

    // the test driver: these calls are not inside a server request, so they are not steps
    HttpClient client = HttpClient.newHttpClient();
    int n = Integer.getInteger("requests", 1);
    for (int i = 0; i < n; i++) {
      call(client, HttpRequest.newBuilder(URI.create(BASE + "/orders?source=test"))
          .header("Content-Type", "application/json").header("Authorization", "Bearer secret")
          .POST(HttpRequest.BodyPublishers.ofString("{\"item\": \"widget\",\n \"qty\": 2}")).build());
      call(client, HttpRequest.newBuilder(URI.create(BASE + "/users")).build());
      call(client, HttpRequest.newBuilder(URI.create(BASE + "/async")).build());
      call(client, HttpRequest.newBuilder(URI.create(BASE + "/form?q=search"))
          .header("Content-Type", "application/x-www-form-urlencoded")
          .POST(HttpRequest.BodyPublishers.ofString("name=J%C3%BCrgen+X&age=3")).build());
      call(client, HttpRequest.newBuilder(URI.create(BASE + "/boom")).build());
      call(client, HttpRequest.newBuilder(URI.create(BASE + "/binary")).build());
    }
    Thread.sleep(500);
    tomcat.stop();
    tomcat.destroy();
  }

  static void call(HttpClient client, HttpRequest request) throws Exception {
    HttpResponse<String> r = client.send(request, HttpResponse.BodyHandlers.ofString());
    System.out.println(request.method() + " " + request.uri() + " -> " + r.statusCode());
  }
}
