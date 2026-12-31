# java25-lab

Learning Java 25 and Spring Boot 4.2 by writing one service twice, the Java 11 / Boot 2.7 way and the modern way, then
measuring what actually changed.

The service is a **quote aggregator**: take a route query, call three simulated suppliers in parallel, merge and compare
prices, store the result in MySQL, return it. All data is made up.

## Modules

| Path | What | Stack |
|---|---|---|
| `legacy/` | the old way, on purpose, with real migration traps left in | JDK 11, Boot 2.7.18, OpenFeign, MyBatis, Jackson 2, `javax` JAXB |
| `modern/` | today a plain port; each lesson replaces one part | JDK 25, Boot 4.2.1, RestClient, Spring Data JPA, Jackson 3, `jakarta` JAXB |
| `mock-supplier/` | three suppliers in one file, no dependencies; latency, error rate, response size and mid-body disconnects are adjustable | JDK 25 |
| `smoke/` | does Boot 4.2 work with Nacos and XXL-Job? Kept apart so `modern` stays clean | Boot 4.2.1, Spring Cloud Alibaba 2025.1.0.0, XXL-Job 3.5.0 |
| `experiments/` | one small program per lesson, `bin/lesson <name>` | JDK 25, Boot 4.2.1 |
| `samples/` | requests, golden answers of both services, and the list of known differences | |

## Run it

Needs Docker, Maven 3.9, Python 3, JDK 11 and JDK 25 (`JAVA11_HOME` / `JAVA25_HOME` if they are not found).

```bash
bin/build            # both services, each with its own JDK
bin/up               # MySQL :13306, mock-supplier :18090, legacy :18011, modern :18025
bin/samples check    # same requests to both; fails on any difference that is not listed
bin/bench -a "modern" -b "modern --spring.threads.virtual.enabled=true"
bin/smoke            # Nacos and XXL-Job round trip, about a minute
bin/lesson 01-records  # the experiment of one lesson
bin/lock bin/lesson 01-records  # same, while nothing else may build or run; plain bin/lock shows who holds the lock
bin/down --all       # stop everything, delete the containers and their data
```

`MODERN_JAVA_HOME` and `MODERN_JVM_ARGS` change the JVM of `modern` alone, for example to try a newer JDK. An experiment with
a file named `jdk` needs that version or later; set `LAB_NEWER_JDK` to its home.

Several git worktrees can build at the same time. A measurement (`bin/bench`, `bin/smoke`, `bin/lock <command>`) runs alone:
the other scripts refuse to start while it runs, and it refuses while they run. The ports are fixed, so only one worktree
can have its services up; the scripts check that the listener is their own.

## Rules for measuring

`bin/bench` enforces them:

1. Change **one** thing. `legacy` against `modern` changes JDK, Boot, ORM and HTTP client at once, so it only shows the overall effect.
2. Warm up first, then interleave the rounds (A B, B A, ...).
3. When the ranges of the two sides overlap, the answer is "no difference".

Load generator, database, suppliers and service share one machine, so read the numbers as comparisons, not as capacity.

## What already differs

Same requests to both services (`samples/known-differences.json`):

| Difference | Legacy | Modern | Cause |
|---|---|---|---|
| `java.util.Date` in UTC | `...00.000+00:00` | `...00.000Z` | Jackson 3 |
| `GET /quotes/1/` | 200 | 404 | Spring 6 dropped trailing-slash matching |

Two more showed up straight after the port and went away when lesson 01 turned the data classes of `modern` into records:

- `"adults": null` for an `int` was a 400, because Jackson 3 refuses null for primitives. The record takes an `Integer` and
  falls back to 1, so it is a 200 again.
- Properties came out in alphabetical order, the Jackson 3 default for classes without a constructor that takes arguments.
  Records keep declaration order, like `legacy`.

The legacy SOAP code relies on `-Dfile.encoding=GB18030`. Start it with UTF-8, the default since JDK 18, and that supplier
fails without a word in the log.

## Lessons

Lesson 03 onwards: [experiments/README.md](experiments/README.md).

**01 records.** `bin/lesson 01-records` tries records with Jackson 3, Spring Data JPA, MyBatis and configuration binding.
Three results worth knowing:

- A missing JSON field for an `int` is 0 in a class but an error in a record, because every constructor argument needs a value.
- `@Entity` on a record starts and even inserts with Hibernate 7.4; it fails on the first read.
- MyBatis maps constructor arguments by column position by default. Two string columns in the wrong order swap silently.

**02 sealed types and pattern matching.** `bin/lesson 02-sealed` adds a fifth kind of supplier result and asks who notices.
It compiles source text at run time, so a compile error is a printed result.

- A string status, an old enum `switch` statement and any `switch` with a `default` all keep compiling, and handle the new case wrongly in silence.
- An enum `switch` *expression* is checked as well. What sealed types add is that every case carries its own data.
- One build reports only the first class with a gap. `-XDshould-stop.ifError=FLOW`, an undocumented javac option, lists them all.
- Recompile only the type and the old caller throws `MatchException`; with a `default` it stays silent.

## License

MIT
