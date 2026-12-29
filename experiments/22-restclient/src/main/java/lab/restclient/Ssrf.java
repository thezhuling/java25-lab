package lab.restclient;

import java.io.File;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * 127.0.0.1 plays the outside world, ::1 the internal network, where the filter has to tell them
 * apart.
 */
class Ssrf {
  static void run() throws Exception {
    var hosts = Files.createTempFile("lab-hosts", null);
    Files.writeString(hosts, "127.0.0.1 localhost partner.test\n::1 inner.test\n");
    // no DNS server is asked, and no proxy: on macOS Java takes over the one from the system
    // settings
    var jvm = List.of("-Djdk.net.hosts.file=" + hosts, "-Dhttp.nonProxyHosts=*");
    String now = Proc.libs(p -> true);
    String affected =
        Proc.libs(p -> !p.getFileName().toString().startsWith("spring-boot-http-client"))
            + File.pathSeparator
            + affected();
    try (var internal = new Peer.Internal()) {
      var partner = Peer.server("127.0.0.1", 0);
      partner.createContext(
          "/go",
          x -> {
            x.getResponseHeaders()
                .set("Location", "http://inner.test:" + internal.port + "/secret");
            x.sendResponseHeaders(302, -1);
            x.close();
          });
      try {
        addresses(internal, now, jvm);
        String go = "http://partner.test:" + partner.getAddress().getPort() + "/go";
        System.out.println(
            "P8 partner.test is allowed and answers 302 to inner.test, which is internal");
        redirect("P8   no filter, JDK client", internal, go, now, jvm, "jdk", "none");
        redirect("P8   filter, JDK client", internal, go, now, jvm, "jdk", "external-and-partner");
        redirect("P8   filter, Apache", internal, go, now, jvm, "apache", "external-and-partner");
        redirect(
            "P8   filter, JDK client, only this module older",
            internal,
            go,
            affected,
            jvm,
            "jdk",
            "external-and-partner");
        redirect(
            "P8   no filter, JDK client, redirects not followed",
            internal,
            go,
            now,
            jvm,
            "jdk",
            "none",
            "dont-follow");

        // the proxy is allowed, and it calls whatever it is asked to
        partner.createContext(
            "/secret",
            x -> {
              var connection =
                  URI.create("http://[::1]:" + internal.port + x.getRequestURI().getPath())
                      .toURL()
                      .openConnection();
              Peer.answer(
                  x, 200, "text/plain", new String(connection.getInputStream().readAllBytes()));
            });
        var proxied =
            List.of(
                jvm.getFirst(),
                "-Dhttp.nonProxyHosts=",
                "-Dhttp.proxyHost=127.0.0.1",
                "-Dhttp.proxyPort=" + partner.getAddress().getPort());
        System.out.println(
            "extra: calling inner.test directly, through a proxy on an allowed address");
        redirect(
            "extra: filter, JDK client, proxy",
            internal,
            "http://inner.test:" + internal.port + "/secret",
            now,
            proxied,
            "jdk",
            "external-and-partner");
        redirect(
            "extra: filter, Apache, proxy",
            internal,
            "http://inner.test:" + internal.port + "/secret",
            now,
            proxied,
            "apache",
            "external-and-partner");
      } finally {
        partner.stop(0);
      }
      try (var boot = new Proc(false, List.of("-Dlab.filter=true"), Caller.class)) {
        String url = "http://127.0.0.1:" + internal.port + "/secret";
        internal.hits.set(0);
        var r = boot.ask("get " + url + " 1");
        System.out.println(
            "P8 the filter as a bean, injected RestClient.Builder: "
                + r.get("error")
                + ", internal service called "
                + internal.hits.getAndSet(0)
                + " times");
        r = boot.ask("create " + url + " 1");
        System.out.println(
            "P8 the filter as a bean, RestClient.create():         "
                + (r.get("failed").equals("0") ? "no error" : r.get("error"))
                + ", internal service called "
                + internal.hits.get()
                + " times");
      }
    } finally {
      Files.delete(hosts);
    }
  }

  static void addresses(Peer.Internal internal, String libs, List<String> jvm) throws Exception {
    System.out.println(
        "P7 internal addresses: a check of the text, and InetAddressFilter.externalAddresses()");
    System.out.printf(
        "P7   %-28s %-18s %-22s %s%n",
        "host", "text check", "hits after text check", "filter: hits, error");
    try (var free = new Proc(libs, jvm, FilterCaller.class, "jdk", "none");
        var filtered = new Proc(libs, jvm, FilterCaller.class, "jdk", "external");
        var apache = new Proc(libs, jvm, FilterCaller.class, "apache", "external")) {
      for (var host :
          List.of(
              "127.0.0.1",
              "localhost",
              "[::1]",
              "[::ffff:127.0.0.1]",
              "2130706433",
              "0.0.0.0",
              "inner.test",
              "169.254.169.254")) {
        String url = "http://" + host + ":" + internal.port + "/secret";
        internal.hits.set(0);
        boolean passes = textCheck(url);
        String through = "-";
        if (passes && !host.startsWith("169.")) { // never really call the metadata address
          free.ask(url);
          through = "" + internal.hits.getAndSet(0);
        }
        String jdk = filtered.ask(url).get("result"), hc = apache.ask(url).get("result");
        System.out.printf(
            "P7   %-28s %-18s %-22s %d, JDK: %s, Apache: %s%n",
            host, passes ? "LETS IT THROUGH" : "stops it", through, internal.hits.get(), jdk, hc);
      }
      String url = "http://no-such-host.test/";
      System.out.println(
          "P7   a host that does not exist: JDK: "
              + filtered.ask(url).get("result")
              + ", Apache: "
              + apache.ask(url).get("result").replaceAll(" in hosts file.*", ""));
    }
  }

  /** What people write by hand. */
  static boolean textCheck(String url) {
    String host = URI.create(url).getHost();
    return !(host.equals("localhost")
        || host.startsWith("127.")
        || host.startsWith("10.")
        || host.startsWith("192.168."));
  }

  static void redirect(
      String what,
      Peer.Internal internal,
      String url,
      String libs,
      List<String> jvm,
      String... args)
      throws Exception {
    internal.hits.set(0);
    try (var p = new Proc(libs, jvm, FilterCaller.class, args)) {
      System.out.printf(
          "%-51s internal service called %d times, caller gets: %s   (%s)%n",
          what + ":", reached(p, url, internal), p.hello.get("result"), p.hello.get("module"));
    }
  }

  private static int reached(Proc p, String url, Peer.Internal internal) throws Exception {
    p.hello.put("result", p.ask(url).get("result"));
    return internal.hits.get();
  }

  static String affected() throws Exception {
    try (var files = Files.list(Proc.jar().resolveSibling("affected"))) {
      return files.map(Path::toString).findFirst().orElseThrow();
    }
  }
}
