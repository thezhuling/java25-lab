package lab.closed;

import com.fasterxml.jackson.annotation.JsonTypeInfo;
import java.util.List;
import java.util.concurrent.Callable;
import tools.jackson.databind.json.JsonMapper;

/** Who notices that a fifth kind of supplier result was added? Every line prints what really happened. Run with bin/lesson 02-sealed. */
public class Sealed {
    // ---- the same four outcomes, three ways to model them; %s is where the fifth one goes ----
    static final String STATUS = "package q; public enum Status { OK, NO_OFFERS, RATE_LIMITED, FAILED%s }";
    static final String RESULT = """
            package q;
            public sealed interface Result {
                record Priced(int offers) implements Result {}
                record NoOffers() implements Result {}
                record RateLimited(int retryAfterSeconds) implements Result {}
                record Failed(String reason) implements Result {}
                %s
            }""";
    static final String TIMEOUT = "record Timeout(int afterMs) implements Result {}";

    static final String BY_STRING = """
            package q;
            public class Caller {
                public static String next(String status) {
                    if (status.equals("NO_OFFERS")) return "nothing to sell";
                    if (status.equals("RATE_LIMITED")) return "back off";
                    if (status.equals("FAILED")) return "alert";
                    return "sell";
                }
            }""";
    static final String ENUM_STATEMENT = """
            package q;
            public class Caller {
                public static String next(Status s) {
                    String r = "(did nothing)";
                    switch (s) {
                        case OK: r = "sell"; break;
                        case NO_OFFERS: r = "nothing to sell"; break;
                        case RATE_LIMITED: r = "back off"; break;
                        case FAILED: r = "alert"; break;
                    }
                    return r;
                }
            }""";
    static final String ENUM_ARROWS = ENUM_STATEMENT.replaceAll("case (\\w+): (.*?;) break;", "case $1 -> $2");
    static final String ENUM_EXPRESSION = """
            package q;
            public class Caller {
                public static String next(Status s) {
                    return switch (s) {
                        case OK -> "sell";
                        case NO_OFFERS -> "nothing to sell";
                        case RATE_LIMITED -> "back off";
                        case FAILED -> "alert";
                    };
                }
            }""";
    static final String SEALED_DEFAULT = """
            package q;
            public class Caller {
                public static String next(Result r) {
                    return switch (r) {
                        case Result.NoOffers() -> "nothing to sell";
                        case Result.RateLimited(int s) -> "back off " + s + " s";
                        case Result.Failed(String why) -> "alert: " + why;
                        default -> "sell";
                    };
                }
            }""";
    static final String SEALED_EXPRESSION = SEALED_DEFAULT.replace("default ->", "case Result.Priced(int n) ->");
    static final String SEALED_STATEMENT = """
            package q;
            public class Caller {
                public static String next(Result r) {
                    var out = new StringBuilder();
                    switch (r) {
                        case Result.Priced(int n) -> out.append("sell");
                        case Result.NoOffers() -> out.append("nothing to sell");
                        case Result.RateLimited(int s) -> out.append("back off");
                        case Result.Failed(String why) -> out.append("alert");
                    }
                    return out.toString();
                }
            }""";

    // ---- for Jackson ----
    sealed interface Plain { record Priced(String name, int offers) implements Plain {} record Failed(String name, String reason) implements Plain {} }
    @JsonTypeInfo(use = JsonTypeInfo.Id.SIMPLE_NAME, property = "kind")
    sealed interface Tagged { record Priced(String name, int offers) implements Tagged {} record Failed(String name, String reason) implements Tagged {} }
    interface WithStatus { String status(); }
    record Failed(String name) implements WithStatus { public String status() { return "FAILED"; } }
    record FailedGetter(String name) { public String getStatus() { return "FAILED"; } }

    public static void main(String[] args) {
        section("1 a fifth outcome is added and everything is compiled again");
        rebuilt("P1 string status, if chain", "", "", BY_STRING);
        rebuilt("P2 enum, old switch statement", STATUS, ", TIMEOUT", ENUM_STATEMENT);
        rebuilt("P2 enum, switch statement with arrows", STATUS, ", TIMEOUT", ENUM_ARROWS);
        rebuilt("P3 enum, switch expression", STATUS, ", TIMEOUT", ENUM_EXPRESSION);
        rebuilt("P4 sealed, switch with default", RESULT, TIMEOUT, SEALED_DEFAULT);
        rebuilt("P5 sealed, switch expression", RESULT, TIMEOUT, SEALED_EXPRESSION);
        rebuilt("P5 sealed, switch statement", RESULT, TIMEOUT, SEALED_STATEMENT);

        section("2 only the type is compiled again, the caller is still the old class file");
        stale("P6 enum, old switch statement", STATUS, ", TIMEOUT", ENUM_STATEMENT);
        stale("P6 enum, switch expression", STATUS, ", TIMEOUT", ENUM_EXPRESSION);
        stale("P6 sealed, switch with default", RESULT, TIMEOUT, SEALED_DEFAULT);
        stale("P6 sealed, switch expression", RESULT, TIMEOUT, SEALED_EXPRESSION);

        section("3 null");
        nullTo("P7 no default", SEALED_EXPRESSION);
        nullTo("P7 with default", SEALED_DEFAULT);
        nullTo("P7 case null, default", SEALED_DEFAULT.replace("default ->", "case null, default ->"));

        section("4 what the compiler refuses");
        refused("P8 only a guarded case for a type", RESULT.formatted(""),
                SEALED_EXPRESSION.replace("Result.RateLimited(int s) ->", "Result.RateLimited(int s) when s > 0 ->"));
        refused("P8 guarded case, then the plain one", RESULT.formatted(""),
                SEALED_EXPRESSION.replace("case Result.RateLimited(int s) ->", "case Result.RateLimited(int s) when s > 60 -> \"give up\";\n case Result.RateLimited(int s) ->"));
        refused("P9 wide case before the narrow one", RESULT.formatted(""),
                SEALED_EXPRESSION.replace("case Result.NoOffers()", "case Result any -> \"?\";\n case Result.NoOffers()"));
        refused("P10 subtype in another package, no module",
                "package q; public sealed interface Shape permits p.Circle {}", "package p; public record Circle() implements q.Shape {}");
        refused("P10 subtype in another file, same package",
                "package q; public sealed interface Shape permits Circle {}", "package q; public record Circle() implements Shape {}");
        refused("P10 same package, not on the permits list",
                "package q; public sealed interface Shape permits Circle {}", "package q; public record Circle() implements Shape {}",
                "package q; public record Square() implements Shape {}");

        section("5 two classes both miss the fifth outcome: how many does one build report?");
        var both = new String[] {RESULT.formatted(TIMEOUT), SEALED_EXPRESSION, SEALED_STATEMENT.replace("class Caller", "class Second")};
        show("javac as it is", () -> new Javac().compile(both));
        show("javac -XDshould-stop.ifError=FLOW", () -> new Javac().compile(List.of("-XDshould-stop.ifError=FLOW"), both));

        section("6 Jackson 3");
        var json = JsonMapper.builder().build();
        show("P11 write, no annotation", () -> json.writeValueAsString(new Plain.Failed("beta", "500")));
        show("P11 read the interface, no annotation", () -> json.readValue("{\"name\":\"beta\",\"reason\":\"500\"}", Plain.class));
        show("P11 write, @JsonTypeInfo", () -> json.writeValueAsString(new Tagged.Failed("beta", "500")));
        show("P11 read, @JsonTypeInfo, no @JsonSubTypes", () -> json.readValue("{\"kind\":\"Failed\",\"name\":\"beta\",\"reason\":\"500\"}", Tagged.class));
        show("P11 write a bare List<Tagged>, type erased", () -> json.writeValueAsString(List.of(new Tagged.Failed("beta", "500"))));
        show("P12 extra method status() on a record", () -> json.writeValueAsString(new Failed("beta")));
        show("P12 extra method getStatus() on a record", () -> json.writeValueAsString(new FailedGetter("beta")));
    }

    static void rebuilt(String what, String type, String fifth, String caller) {
        var before = new Javac();
        var after = new Javac();
        var first = type.isEmpty() ? before.compile(caller) : before.compile(type.formatted(""), caller);
        if (!first.isEmpty()) throw new IllegalStateException(what + " must compile with four outcomes: " + first);
        var errors = type.isEmpty() ? after.compile(caller) : after.compile(type.formatted(fifth), caller);
        show(what, () -> errors.isEmpty() ? "compiles; a timeout gives: " + next(after) : "COMPILE ERROR " + errors);
    }

    static void stale(String what, String type, String fifth, String caller) {
        var javac = new Javac();
        mustBeEmpty(javac.compile(type.formatted(""), caller));
        mustBeEmpty(javac.compile(type.formatted(fifth)));
        show(what, () -> "a timeout gives: " + next(javac));
    }

    static void nullTo(String what, String caller) {
        var javac = new Javac();
        mustBeEmpty(javac.compile(RESULT.formatted(""), caller));
        show(what, () -> call(javac.load(), "q.Result", null));
    }

    static void refused(String what, String... sources) {
        var errors = new Javac().compile(sources);
        show(what, () -> errors.isEmpty() ? "compiles" : "COMPILE ERROR " + errors);
    }

    /** Calls Caller.next with the fifth outcome, whichever way it is modelled. */
    static Object next(Javac javac) throws Exception {
        var in = javac.load();
        var parameter = in.loadClass("q.Caller").getDeclaredMethods()[0].getParameterTypes()[0];
        Object timeout = parameter == String.class ? "TIMEOUT"
                : parameter.isEnum() ? List.of(parameter.getEnumConstants()).getLast()
                : in.loadClass("q.Result$Timeout").getConstructor(int.class).newInstance(2000);
        return call(in, parameter.getName(), timeout);
    }

    static Object call(ClassLoader in, String parameter, Object value) throws Exception {
        var type = parameter.equals("java.lang.String") ? String.class : in.loadClass(parameter);
        return in.loadClass("q.Caller").getMethod("next", type).invoke(null, value);
    }

    static void mustBeEmpty(List<String> errors) { if (!errors.isEmpty()) throw new IllegalStateException(errors.toString()); }

    static void section(String s) { System.out.println("\n== " + s); }

    static void show(String what, Callable<?> c) {
        String out;
        try { out = String.valueOf(c.call()); }
        catch (Throwable t) {
            var root = t;
            while (root.getCause() != null) root = root.getCause();
            out = "ERROR " + root.getClass().getSimpleName() + ": " + String.valueOf(root.getMessage()).lines().findFirst().orElse("");
        }
        System.out.printf("%-46s -> %s%n", what, out);
    }
}
