package lab.migration;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;

/** The rules of tools/samples.py for one service: compare by path, numbers keep their digits. */
class Samples {
  static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
          .build();
  private static final HttpClient HTTP =
      HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

  record Answer(int status, String body) {}

  /** Differences by sample name; {@code sameBytes} counts the bodies that are equal as text. */
  record Outcome(Map<String, Map<String, String>> differences, int total, int sameBytes) {}

  static Answer call(int port, JsonNode request) throws Exception {
    var b =
        HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + request.get("path").asString()))
            .timeout(Duration.ofSeconds(15))
            .header("Content-Type", "application/json");
    var body = request.get("body");
    b.method(
        request.get("method").asString(),
        body == null
            ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(body.toString()));
    try {
      var r = HTTP.send(b.build(), BodyHandlers.ofString());
      return new Answer(r.statusCode(), r.body());
    } catch (IOException e) {
      return new Answer(-1, "\"" + e.getClass().getSimpleName() + "\"");
    }
  }

  static Answer golden(Path file) throws IOException {
    var text = Files.readString(file).stripTrailing().split("\n", 2);
    return new Answer(Integer.parseInt(text[0]), text.length > 1 ? text[1] : "");
  }

  static Outcome replay(int port, Path requests, Path golden) throws Exception {
    var differences = new LinkedHashMap<String, Map<String, String>>();
    int total = 0, same = 0;
    for (var r : JSON.readTree(Files.readString(requests))) {
      var name = r.get("name").asString();
      var want = golden(golden.resolve(name + ".txt"));
      var got = call(port, r);
      var d = diff(want, got);
      if (!d.isEmpty()) differences.put(name, d);
      total++;
      var body = got.body.replaceAll("\"timestamp\":\"[^\"]*\"", "\"timestamp\":null");
      if (got.status == want.status && body.equals(want.body)) same++;
    }
    return new Outcome(differences, total, same);
  }

  /** Paths whose value differs. With another status the bodies are not worth comparing. */
  static Map<String, String> diff(Answer want, Answer got) {
    if (want.status != got.status) return Map.of("$status", want.status + " -> " + got.status);
    var a = flat(want.body);
    var b = flat(got.body);
    var keys = new TreeSet<>(a.keySet());
    keys.addAll(b.keySet());
    var result = new LinkedHashMap<String, String>();
    for (var k : keys)
      if (!Objects.equals(a.get(k), b.get(k)))
        result.merge(
            k.replaceAll("\\[\\d+]", "[]"),
            a.getOrDefault(k, "<absent>") + " -> " + b.getOrDefault(k, "<absent>"),
            (first, _) -> first);
    return result;
  }

  private static Map<String, String> flat(String body) {
    var result = new LinkedHashMap<String, String>();
    try {
      flat(JSON.readTree(body), "$", result);
    } catch (JacksonException e) {
      result.put("$text", body);
    }
    return result;
  }

  private static void flat(JsonNode v, String path, Map<String, String> to) {
    if (v.isObject() && !v.isEmpty()) {
      for (var e : v.properties())
        if (!e.getKey().equals("timestamp")) flat(e.getValue(), path + "." + e.getKey(), to);
    } else if (v.isArray() && !v.isEmpty()) {
      for (int i = 0; i < v.size(); i++) flat(v.get(i), path + "[" + i + "]", to);
    } else {
      to.put(path, v.toString());
    }
  }
}
