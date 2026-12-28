package lab.testing.app;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import lab.testing.run.Report;
import org.junit.jupiter.api.Test;
import org.junit.runner.RunWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.junit4.SpringRunner;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.client.RestTestClient;

/** P1, P3: what still works after the package names have been corrected. */
@SuppressWarnings({"removal", "deprecation"})
public class MigrationTests {
    @SpringBootTest
    static class MockMvcWithoutAnnotation {
        @Test
        void inject(@Autowired MockMvc mvc) { }
    }

    @SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
    static class TestRestTemplateWithoutAnnotation {
        @Test
        void inject(@Autowired TestRestTemplate http) { }
    }

    @SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
    static class RestTestClientWithoutAnnotation {
        @Test
        void inject(@Autowired RestTestClient http) { }
    }

    @SpringBootTest
    @AutoConfigureRestTestClient
    static class RestTestClientWithAnnotation {
        @Test
        void inject(@Autowired RestTestClient http) { http.get().uri("/quotes/1").exchange().expectStatus().isNotFound(); }
    }

    /** JUnit 4, as it was written for Boot 1.x and early 2.x. Only the package of AutoConfigureMockMvc is new. */
    @RunWith(SpringRunner.class)
    @SpringBootTest
    @AutoConfigureMockMvc
    public static class JUnit4Style {
        @Autowired public MockMvc mvc;

        @org.junit.Test
        public void find() throws Exception { mvc.perform(get("/quotes/1")).andExpect(status().isNotFound()); }
    }

    @SpringBootTest
    @AutoConfigureMockMvc
    @AutoConfigureRestTestClient
    static class BoomMock {
        @Test
        void mockMvc(@Autowired MockMvc mvc) { Report.outcome("MockMvc", () -> mvc.perform(get("/boom")).andReturn().getResponse().getStatus()); }

        @Test
        void restTestClient(@Autowired RestTestClient http) { Report.outcome("RestTestClient, mock", () -> answer(http)); }
    }

    @SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
    @AutoConfigureRestTestClient
    @AutoConfigureTestRestTemplate
    static class BoomPort {
        @Test
        void restTestClient(@Autowired RestTestClient http) { Report.outcome("RestTestClient, real port", () -> answer(http)); }
    }

    static String answer(RestTestClient http) {
        var r = http.get().uri("/boom").exchange().returnResult(String.class);
        return r.getStatus() + " " + String.valueOf(r.getResponseBody()).replaceAll("\"timestamp\":\"[^\"]*\"", "\"timestamp\":...");
    }
}
