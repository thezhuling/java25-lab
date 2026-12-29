package lab.testing.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.transaction.annotation.Transactional;

/** P4: the same test twice, once in a slice and once with the whole application. */
class SliceTests {
  @AutoConfigureRestTestClient
  abstract static class Web {
    @MockitoBean QuoteService service;
    @Autowired RestTestClient http;

    @Test
    void find() {
      when(service.origin(7)).thenReturn("HKG");
      http.get()
          .uri("/quotes/7")
          .exchange()
          .expectStatus()
          .isOk()
          .expectBody()
          .jsonPath("$.origin")
          .isEqualTo("HKG");
    }
  }

  @WebMvcTest
  static class WebSlice extends Web {}

  @SpringBootTest
  @AutoConfigureMockMvc
  static class WebFull extends Web {}

  abstract static class Jpa {
    @Autowired Quotes quotes;

    @Test
    void save() {
      quotes.saveAndFlush(new Quote("HKG"));
      assertEquals(1, quotes.count());
    }
  }

  @DataJpaTest(showSql = false)
  static class JpaSlice extends Jpa {}

  @SpringBootTest
  @Transactional
  static class JpaFull extends Jpa {}
}
