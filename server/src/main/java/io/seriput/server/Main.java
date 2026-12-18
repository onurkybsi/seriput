package io.seriput.server;

import static java.util.Optional.ofNullable;

import java.io.IOException;

final class Main {
  public static void main() throws IOException, InterruptedException {
    SeriputServer server = SeriputServer.builder(port()).ioWorkerCount(ioWorkerCount()).build();
    addShutdownHookToClose(server);
    server.start();
    server.awaitShutdown();
  }

  private static int port() {
    return ofNullable(System.getenv("SERIPUT_PORT")).map(Integer::parseInt).orElse(8080);
  }

  private static int ioWorkerCount() {
    return ofNullable(System.getenv("SERIPUT_IO_WORKER_COUNT")).map(Integer::parseInt).orElse(2);
  }

  // Note: Shutdown hook won't fire when running via `./gradlew :server:run` because Gradle kills
  // the forked JVM without delivering SIGTERM. Use `installDist` scripts or `java -cp` directly.
  private static void addShutdownHookToClose(SeriputServer server) {
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(
                () -> {
                  try {
                    server.close();
                  } catch (Exception e) {
                    System.err.println("Failed to close server: " + e);
                  }
                }));
  }
}
