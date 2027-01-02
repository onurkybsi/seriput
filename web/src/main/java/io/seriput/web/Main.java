package io.seriput.web;

import static java.lang.System.Logger.Level.ERROR;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static tools.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS;
import static tools.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.seriput.client.SeriputClient;
import io.seriput.client.exception.InvalidRequestException;
import io.seriput.client.exception.NotFoundException;
import io.seriput.common.ObjectMapperProvider;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;
import tools.jackson.databind.node.NullNode;

final class Main {
  private static final String ENTRY_PATH = "/api/entry";
  private static final ObjectReader JSON_READER =
      ObjectMapperProvider.getInstance().readerFor(JsonNode.class).with(USE_BIG_DECIMAL_FOR_FLOATS);
  private static final System.Logger LOGGER = System.getLogger(Main.class.getName());
  private static final int MAX_BODY_BYTES = 1024 * 1024;
  private static final String TEXT = "text/plain; charset=utf-8";

  public static void main(String[] args) throws Exception {
    var env = System.getenv();
    var host = env.getOrDefault("SERIPUT_HOST", "127.0.0.1");
    int port = Integer.parseInt(env.getOrDefault("SERIPUT_PORT", "8080"));
    int webPort = Integer.parseInt(env.getOrDefault("SERIPUT_WEB_PORT", "8081"));
    byte[] page;
    try (var resource = Main.class.getResourceAsStream("/index.html")) {
      page = resource.readAllBytes();
    }

    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", webPort), 0);
    SeriputClient client;
    try {
      client = SeriputClient.builder(host, port).build();
    } catch (IOException | RuntimeException e) {
      server.stop(0);
      throw e;
    }

    var executor = Executors.newVirtualThreadPerTaskExecutor();
    server.setExecutor(executor);
    server.createContext("/", exchange -> servePage(exchange, page));
    server.createContext(ENTRY_PATH, exchange -> handleEntry(exchange, client));
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(
                () -> {
                  server.stop(0);
                  executor.shutdownNow();
                  try {
                    client.close();
                  } catch (Exception e) {
                    LOGGER.log(ERROR, "Failed to close the Seriput client", e);
                  }
                }));
    server.start();
    System.out.printf(
        "Seriput Web listening at http://127.0.0.1:%d/%n", server.getAddress().getPort());
  }

  private static void servePage(HttpExchange exchange, byte[] page) throws IOException {
    try (exchange) {
      if (!"/".equals(exchange.getRequestURI().getRawPath())) {
        sendText(exchange, 404, "Page not found.");
      } else if (!"GET".equals(exchange.getRequestMethod())) {
        exchange.getResponseHeaders().set("Allow", "GET");
        sendText(exchange, 405, "Method not allowed.");
      } else {
        send(exchange, 200, "text/html; charset=utf-8", page);
      }
    }
  }

  private static void handleEntry(HttpExchange exchange, SeriputClient client) throws IOException {
    try (exchange) {
      if (!ENTRY_PATH.equals(exchange.getRequestURI().getRawPath())) {
        sendText(exchange, 404, "Endpoint not found.");
        return;
      }
      var query = exchange.getRequestURI().getRawQuery();
      var key =
          query != null && query.startsWith("key=")
              ? URLDecoder.decode(query.substring(4), UTF_8)
              : "";
      if (key.isEmpty()) {
        sendText(exchange, 400, "Enter a key.");
        return;
      }

      try {
        switch (exchange.getRequestMethod()) {
          case "GET" -> {
            var value = client.get(key, StoredJson.class).get(5, SECONDS);
            send(
                exchange,
                200,
                "application/json",
                ObjectMapperProvider.getInstance()
                    .writerWithDefaultPrettyPrinter()
                    .writeValueAsBytes(value.node()));
          }
          case "PUT" -> putEntry(exchange, client, key);
          case "DELETE" -> {
            client.delete(key).get(5, SECONDS);
            exchange.sendResponseHeaders(204, -1);
          }
          default -> {
            exchange.getResponseHeaders().set("Allow", "GET, PUT, DELETE");
            sendText(exchange, 405, "Method not allowed.");
          }
        }
      } catch (ExecutionException e) {
        switch (e.getCause()) {
          case NotFoundException _ -> sendText(exchange, 404, "Key not found.");
          case InvalidRequestException _ ->
              sendText(exchange, 400, "Seriput rejected the request.");
          default -> {
            LOGGER.log(ERROR, "Seriput request failed", e.getCause());
            sendText(exchange, 502, "Seriput request failed.");
          }
        }
      } catch (TimeoutException e) {
        sendText(exchange, 504, "Seriput did not respond in time.");
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        sendText(exchange, 503, "Request interrupted.");
      }
    }
  }

  private static void putEntry(HttpExchange exchange, SeriputClient client, String key)
      throws IOException, ExecutionException, TimeoutException, InterruptedException {
    byte[] body = exchange.getRequestBody().readNBytes(MAX_BODY_BYTES + 1);
    if (body.length > MAX_BODY_BYTES) {
      sendText(exchange, 413, "JSON exceeds the 1 MiB limit.");
      return;
    }
    JsonNode value;
    try {
      value = JSON_READER.with(FAIL_ON_TRAILING_TOKENS).readValue(body);
    } catch (JacksonException e) {
      sendText(exchange, 400, "Enter a valid JSON value.");
      return;
    }
    client.put(key, value).get(5, SECONDS);
    exchange.sendResponseHeaders(204, -1);
  }

  private static void sendText(HttpExchange exchange, int status, String message)
      throws IOException {
    send(exchange, status, TEXT, message.getBytes(UTF_8));
  }

  private static void send(HttpExchange exchange, int status, String contentType, byte[] body)
      throws IOException {
    exchange.getResponseHeaders().set("Content-Type", contentType);
    exchange.getResponseHeaders().set("Cache-Control", "no-store");
    exchange.sendResponseHeaders(status, body.length);
    exchange.getResponseBody().write(body);
  }

  // The client uses its own mapper for GET. Keep decimal precision for this value type.
  @JsonDeserialize(using = StoredJson.Deserializer.class)
  private record StoredJson(JsonNode node) {
    private static final class Deserializer extends ValueDeserializer<StoredJson> {
      @Override
      public StoredJson deserialize(JsonParser parser, DeserializationContext context) {
        return new StoredJson(JSON_READER.readValue(parser));
      }

      @Override
      public StoredJson getNullValue(DeserializationContext context) {
        return new StoredJson(NullNode.getInstance());
      }
    }
  }
}
