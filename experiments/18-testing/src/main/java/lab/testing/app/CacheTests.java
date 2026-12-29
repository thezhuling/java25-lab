package lab.testing.app;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.client.RestTestClient;

/** P5: five classes with the same test. How many contexts do they need? */
@AutoConfigureRestTestClient
abstract class CacheTests {
  @Autowired RestTestClient http;

  @Test
  void missing() {
    http.get().uri("/quotes/0").exchange().expectStatus().isNotFound();
  }

  static class Same {
    @SpringBootTest
    static class T1 extends CacheTests {}

    @SpringBootTest
    static class T2 extends CacheTests {}

    @SpringBootTest
    static class T3 extends CacheTests {}

    @SpringBootTest
    static class T4 extends CacheTests {}

    @SpringBootTest
    static class T5 extends CacheTests {}
  }

  static class SameMock {
    @SpringBootTest
    static class T1 extends CacheTests {
      @MockitoBean QuoteService service;
    }

    @SpringBootTest
    static class T2 extends CacheTests {
      @MockitoBean QuoteService service;
    }

    @SpringBootTest
    static class T3 extends CacheTests {
      @MockitoBean QuoteService service;
    }

    @SpringBootTest
    static class T4 extends CacheTests {
      @MockitoBean QuoteService service;
    }

    @SpringBootTest
    static class T5 extends CacheTests {
      @MockitoBean QuoteService service;
    }
  }

  static class MockFieldNames {
    @SpringBootTest
    static class T1 extends CacheTests {
      @MockitoBean QuoteService service1;
    }

    @SpringBootTest
    static class T2 extends CacheTests {
      @MockitoBean QuoteService service2;
    }

    @SpringBootTest
    static class T3 extends CacheTests {
      @MockitoBean QuoteService service3;
    }

    @SpringBootTest
    static class T4 extends CacheTests {
      @MockitoBean QuoteService service4;
    }

    @SpringBootTest
    static class T5 extends CacheTests {
      @MockitoBean QuoteService service5;
    }
  }

  static class Properties {
    @SpringBootTest(properties = "lab.n=1")
    static class T1 extends CacheTests {}

    @SpringBootTest(properties = "lab.n=2")
    static class T2 extends CacheTests {}

    @SpringBootTest(properties = "lab.n=3")
    static class T3 extends CacheTests {}

    @SpringBootTest(properties = "lab.n=4")
    static class T4 extends CacheTests {}

    @SpringBootTest(properties = "lab.n=5")
    static class T5 extends CacheTests {}
  }

  static class Dirty {
    @SpringBootTest
    @DirtiesContext
    static class T1 extends CacheTests {}

    @SpringBootTest
    @DirtiesContext
    static class T2 extends CacheTests {}

    @SpringBootTest
    @DirtiesContext
    static class T3 extends CacheTests {}

    @SpringBootTest
    @DirtiesContext
    static class T4 extends CacheTests {}

    @SpringBootTest
    @DirtiesContext
    static class T5 extends CacheTests {}
  }
}
