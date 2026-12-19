package io.seriput.e2e;

import io.seriput.client.SeriputClient;
import java.io.IOException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.TestInstance;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class AbstractE2ETest {
  @Container private static final SeriputContainer server = new SeriputContainer();

  SeriputClient underTest;

  @BeforeAll
  final void setUp() throws IOException {
    underTest = SeriputClient.builder(server.getHost(), server.getFirstMappedPort()).build();
  }

  @AfterAll
  final void tearDown() throws Exception {
    if (underTest != null) {
      underTest.close();
    }
  }

  static SeriputClient newClient(int poolSize) throws IOException {
    return SeriputClient.builder(server.getHost(), server.getFirstMappedPort())
        .poolSize(poolSize)
        .build();
  }
}
