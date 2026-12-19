package io.seriput.e2e;

import java.nio.file.Path;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.images.builder.ImageFromDockerfile;

final class SeriputContainer extends GenericContainer<SeriputContainer> {
  private static final int PORT = 8080;

  SeriputContainer() {
    super(
        new ImageFromDockerfile()
            .withFileFromPath("Dockerfile", Path.of("../server/Dockerfile"))
            .withFileFromPath("gradlew", Path.of("../gradlew"))
            .withFileFromPath("gradle", Path.of("../gradle"))
            .withFileFromPath("buildSrc", Path.of("../buildSrc"))
            .withFileFromPath("common", Path.of("../common"))
            .withFileFromPath("server", Path.of("../server")));
    withExposedPorts(PORT);
  }
}
