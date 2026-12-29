package lab.testing.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import lab.testing.run.Report;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.client.RestTestClient;

/**
 * P2: the same three tests with three clients. Inside one environment only the client differs.
 * TestRestTemplate needs a real port, a mock environment with its annotation does not even start,
 * so only the port variants have it.
 */
@SuppressWarnings("removal")
@AutoConfigureMockMvc
@AutoConfigureRestTestClient
abstract class ClientTests {
  @Autowired Quotes quotes;
  long id;

  @BeforeEach
  void data() {
    id = quotes.save(new Quote("HKG")).id;
  }

  abstract void found(long id) throws Exception;

  abstract void missing() throws Exception;

  @Test
  void returnsTheQuote() throws Exception {
    found(id);
  }

  @Test
  void returns404() throws Exception {
    missing();
  }

  @Test
  void manyRequests() throws Exception {
    Report.perRequest(() -> found(id));
  }

  static class UsesMockMvc extends ClientTests {
    @Autowired MockMvc mvc;

    @Override
    void found(long id) throws Exception {
      mvc.perform(get("/quotes/" + id))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.origin").value("HKG"));
    }

    @Override
    void missing() throws Exception {
      mvc.perform(get("/quotes/0")).andExpect(status().isNotFound());
    }
  }

  static class UsesRestTestClient extends ClientTests {
    @Autowired RestTestClient http;

    @Override
    void found(long id) {
      http.get()
          .uri("/quotes/" + id)
          .exchange()
          .expectStatus()
          .isOk()
          .expectBody()
          .jsonPath("$.origin")
          .isEqualTo("HKG");
    }

    @Override
    void missing() {
      http.get().uri("/quotes/0").exchange().expectStatus().isNotFound();
    }
  }

  static class UsesTestRestTemplate extends ClientTests {
    record Body(String origin) {}

    @Autowired TestRestTemplate http;

    @Override
    void found(long id) {
      var r = http.getForEntity("/quotes/" + id, Body.class);
      assertEquals(HttpStatus.OK, r.getStatusCode());
      assertEquals("HKG", r.getBody().origin());
    }

    @Override
    void missing() {
      assertEquals(
          HttpStatus.NOT_FOUND, http.getForEntity("/quotes/0", String.class).getStatusCode());
    }
  }

  @SpringBootTest
  static class MockWithMockMvc extends UsesMockMvc {}

  @SpringBootTest
  static class MockWithRestTestClient extends UsesRestTestClient {}

  @SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
  @AutoConfigureTestRestTemplate
  static class PortWithTestRestTemplate extends UsesTestRestTemplate {}

  @SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
  @AutoConfigureTestRestTemplate
  static class PortWithRestTestClient extends UsesRestTestClient {}
}
