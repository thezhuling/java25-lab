# Lessons 03 onwards

Each line is something the experiment prints. `P1`, `P2`, ... in the output are predictions that were written down before the first run.

**03 gatherers and smaller language features.** `bin/lesson 03-gatherers`

- `windowFixed` + `limit` reads 20 elements where collect-then-loop reads 1000. A hand-written iterator loop is just as lazy; a gatherer is the reusable form.
- An integrator that may stop by itself must use `Integrator.of`. With `ofGreedy` the compiler says nothing and the result is wrong: 400 elements instead of 4.
- A combiner on a gatherer that emits while it reads gives duplicates, but only in a parallel stream.
- A field assigned before `super(...)` is visible to the overridden method the parent constructor calls; assigned after, it is still null.

**04 null safety.** `bin/lesson 04-null-safety` compiles small packages with JSpecify, Error Prone and NullAway on JDK 25, then runs the same classes.

- `@NullMarked` alone changes nothing. The checker finds five problems; fixing one return type moves the problem to its caller, so compile until nothing is left.
- `@Nullable String[]` means nullable elements in JSpecify and a nullable array with the old Spring annotation. Changing only the import flips the meaning.
- Zero reports is not zero nulls: Jackson, reflection and unmarked libraries still deliver them. Check at the border.

**05 virtual threads.** `bin/lock bin/lesson 05-virtual-threads`, about a minute; `LAB_SMALL=1` for a quick look. Numbers from one 10-core Mac.

- 10,000 tasks that wait 100 ms: 5.2 s on a pool of 200, 0.12 s with one virtual thread each. With both kinds limited to 200 there is no difference, so the gain is the missing limit, not a faster thread.
- Pure computation: no difference.
- macOS stops one process at about 4,070 platform threads. 10,000 waiting virtual threads added 15 OS threads.
- The scheduler does not preempt: on one carrier, a virtual thread that computes for 300 ms delays the next one by 300 ms.

**06 pinning.** `bin/lock bin/lesson 06-pinning`, about a minute. Needs the MySQL of `bin/up` and a JDK 21 (`JAVA21_HOME`). Numbers from one 10-core Mac.

- 40 virtual threads, each with its own connection, run `SELECT SLEEP(0.2)` on 2 carriers. JDK 21 with Connector/J 8.0.33 takes 4063 ms; the floor is 40 / 2 batches x 200 ms = 4000 ms. A newer driver (26.10.0) or JDK 25 alone brings it to about 205 ms, and doing both adds nothing.
- On JDK 21, entering a contended `synchronized`, `Object.wait` and waiting for another thread's class initializer all keep the carrier without a `jdk.VirtualThreadPinned` event. On JDK 25 `-Djdk.tracePinnedThreads` prints nothing, so its silence proves nothing.
- Four cases still keep the carrier on JDK 25: blocking in a static initializer, waiting for another thread to finish one, blocking in a class loader, and blocking in Java code called back from native code. Each one produces an event with a reason.
- Raising `maxPoolSize` to 256 does not help any of these four, nor the two `synchronized` cases on JDK 21. It helps only `Object.wait` on JDK 21, where the program prints `carrier free` although the scheduler added a thread and the carrier was not given back.

**07 what a thread pool is still good for.** `bin/lock bin/lesson 07-thread-pools`, under two minutes; `LAB_SMALL=1` for a quick look. Numbers from one 10-core Mac.

- Limiting and reusing threads are two things. A downstream that handles 40 calls and lets 60 wait answers all 400 calls behind a pool of 40, and also behind 400 virtual threads with a semaphore of 40. Without a limit it answers 100 and refuses 300, with a cached pool as well as with virtual threads.
- `spring.threads.virtual.enabled=true` alone does the same to `@Async` without an executor of your own: from 8 at a time and 400 answered to 100 answered and 300 refused. An own `ThreadPoolTaskExecutor` is not affected.
- `simple.concurrency-limit=40` and `@ConcurrencyLimit(40)` both repair it, but a different thread waits: submitting 400 calls takes 497 ms with the first and 5.8 ms with the second.
- An `@Async` without a name ignores a plain `ExecutorService` bean unless it is called `taskExecutor`: 60 of 60 blocked calls run on new platform threads, even with the virtual thread switch on. `@Async("ownPool")` uses the pool; `spring.task.execution.mode=force` brings Boot's executor back.

**08 scoped values.** `bin/lesson 08-scoped-values`, a few seconds; it uses an in-memory database. Only what a task can read, no timings.

- A thread pool, a virtual thread per task, `new Thread` and `CompletableFuture` all start without the caller's `ThreadLocal`, MDC or scoped value. Only `StructuredTaskScope.fork` passes a scoped value on, and that API is still a preview in JDK 25. Without it, read the value before the submit and bind it again inside the task.
- `InheritableThreadLocal` is right with one new thread per task and wrong on a pool: with one worker, requests A, B and C all read A.
- When `CallerRunsPolicy` runs the task in the submitting thread, a final `MDC.clear()` wipes the submitter's own MDC. Putting the previous map back avoids that; a scoped value restores itself.
- Caching an object in a `ThreadLocal`, 1000 tasks: 8 objects on a pool of 8, 1000 with a virtual thread per task.
- `spring.task.execution.propagate-context=true` alone did not carry the MDC to `@Async`. It did after `Slf4jThreadLocalAccessor` was registered by hand; a `TaskDecorator` bean also works.

**09 structured concurrency (preview in 25).** `bin/lesson 09-structured-concurrency`, about 20 seconds. Set `LAB_NEWER_JDK` to the home of a newer JDK to also run the cross-version check; the last bullet was measured with JDK 27.

- One of three suppliers fails after 100 ms. With `CompletableFuture`, joining the failing one first, two tasks are still running when the caller finds out, and both run to completion even after `cancel(true)`. With a `StructuredTaskScope` none is running once the block is left, and the other two were interrupted.
- An executor in try-with-resources without cancellation reports the failure only after about 900 ms, because `close()` waits for everyone. A scope waits too: if the tasks ignore interrupts, `join()` throws on time but leaving the block still takes about 900 ms.
- A limit of 300 ms for the group: `get(300 ms)` on each future never times out and takes about 750 ms. `invokeAll` with a timeout returns on time, with the finished task marked `SUCCESS` and the others cancelled. In 25, `withTimeout` throws, and `get()` on the finished subtask fails as well.
- A class that uses the preview API, compiled by 25, is refused by JDK 27 even with `--enable-preview`; a plain class from the same `javac` call runs. The simplest source compiles again on 27, the one that uses joiners and exception types does not.

**10 JFR method timing.** `bin/lock bin/lesson 10-jfr`, about a minute and a half; `LAB_SMALL=1` for a quick look. Numbers from one 10-core Mac.

- The built-in `hot-methods` view puts a regex method first, at 17%. Grouped by the first frame of our own, `validFlightNo` leads with 47%. Method timing shows why: 4,001 `Pattern.compile(String)` calls in 100 requests, 1 after the fix. Time fell 39%, allocation per request from 78,880 to 24,160 bytes.
- A misspelled method, `.` instead of `::`, a wildcard or an abstract interface method gives no error and no rows. While a recording runs, the timing view is empty by default: dump first, or set `jdk.MethodTiming#period=1s`.
- On a method of 1.9 ns, timing adds about 35 ns per call and tracing about 341 ns. Recording with `default` or `profile` and no method filter: ranges overlap with no recording, no difference.
- JDK 11 records the same program, and `jfr view hot-methods` of JDK 25 reads the file. Passing `method-timing` to JDK 11 stops the JVM from starting.

**11 troubleshooting virtual threads.** `bin/lesson 11-vthread-troubleshooting`, a bit over a minute; JDK 21 is looked up and skipped if missing, `LAB_OLDER_JDK25=<home of a 25.0.2>` adds that version. `LAB_FAULT=A` (or `B`, `C`) starts the exercise instead: a service with a fault to find from outside. Do not read `Blind.java` first.

- `jstack` and `findDeadlockedThreads` find a deadlock of two platform threads. With two virtual threads neither reports a deadlock, on any version tried (21.0.8, 25.0.2, 25.0.5.1); the same goes for one of each on 25.0.5.1.
- `jcmd <pid> Thread.dump_to_file` lists the waiting virtual threads. On 21.0.8 it has names and stacks only; 25.0.2 adds states and monitors; the owner of a `ReentrantLock` is missing on 25.0.2 and there on 25.0.5.1. It never says "deadlock", you follow the owners yourself.
- Two dumps 3 s apart tell the faults apart. Saturated: exactly 10 threads in the downstream call for 10 permits, and all 10 replaced. Leaked permits: 21, then 76 threads waiting, none of the first 21 gone, nobody downstream.
- The default JFR settings record nothing when a virtual thread waits for a lock or a permit on 25.0.5.1. Five contended `synchronized` waits gave five `JavaMonitorEnter` events on 21.0.8 and none on 25.0.5.1.

**12 auto-configuration and modules.** `bin/lesson 12-autoconfig-modules`, under a minute. Every row is a fresh JVM, Boot 2.7.18 against 4.2.1, behaviour only.

- With only `flyway-core`, 2.7.18 creates the table. 4.2.1 starts without a warning, creates nothing, and the condition report never mentions Flyway. Adding `spring-boot-flyway` brings it back.
- A starter registered only in `spring.factories` works on 2.7.18 and is silently ignored on 4.2.1; `AutoConfiguration.imports` works on both. That key was removed in Boot 3.0, not 4.0, and other keys of the file, such as `ApplicationListener`, are still read.
- `spring.autoconfigure.exclude` with the old class name of `DataSourceAutoConfiguration` excludes nothing on 4.2.1, yet the report still lists it under exclusions.
- `spring-boot-starter-classic` raises the candidates from 27 to 295 and the active auto-configurations from 19 to 31, so it is not free of side effects.

**13 container: BeanRegistrar, fallback beans, background initialization.** `bin/lesson 13-container`, about 20 seconds. Spring Boot 4.2.1, Spring Framework 7.1.1. The AOT part only generates sources; it does not compile or run them.

- All three programmatic ways follow the configuration from 3 to 5 suppliers, and `BeanRegistrar` is not the shortest: 11 lines, against 9 for a `BeanDefinitionRegistryPostProcessor` written as a lambda. The difference is AOT: with a lambda as supplier, only `BeanRegistrar` gets through code generation. `ImportBeanDefinitionRegistrar` with plain constructor arguments works too, but not with a `Duration` among them.
- Moving from `@Bean` methods to `BeanRegistrar` silently drops the inferred `shutdown()` call: 3 of 3 clients closed before, 0 of 3 after. An `AutoCloseable` bean is still closed.
- With one regular bean, a single injection point without a qualifier never gets the `@Fallback` bean. With two regular beans, a parameter named like the fallback bean selects the fallback.
- The reference documentation says dependents wait for a `BACKGROUND` bean. On 7.1.1, a dependent declared right after it failed in 36 of 40 starts with `BeanCurrentlyInCreationException`. The count varies from run to run; inject an `ObjectProvider` instead.

**14 configuration: precedence, records, certificate reload.** `bin/lesson 14-config`, about half a minute. Behaviour only, no timings.

- One key in 12 places: a plain `application.yml` outside the jar beats `application-<profile>.yml` inside it. Location is compared first, the profile only decides within one location. "Inside" is a directory at the front of the classpath here.
- An environment variable for a map entry (`DEMO_LIMITS_ALPHABETA=5`) adds the key `alphabeta` and also changes the existing `alphaBeta` from the file.
- With `ignoreUnknownFields = false` a misspelled key stops the start if it is in a file or on the command line. In an environment variable or a system property it is still ignored.
- After a change of issuer the server hands out the new certificate without a restart, but a `RestClient` built earlier fails on every new connection while its pooled connection still works. If the new certificate arrives a quiet period before its key, handshakes fail; with `verify-keys=true` the old certificate stays in use.

**15 retries, concurrency limit, circuit breaker.** `bin/lock bin/lesson 15-retry`, about 160 seconds; `LAB_SMALL=1` for a quick look. Numbers from one Mac, medians of 3 rounds, Spring 7.1.1.

- A supplier that can do 800 requests/s freezes for 1.5 s under 400 calls/s. Without retries it recovers after 0.7 s. With three retries each call becomes 4 requests, and it does not recover within the 3.5 s observed. Backoff and jitter lower the peak but do not save it here: the waits are shorter than the outage, and 4 x 400/s is more than it can do.
- Added inside those retries (retries with backoff and jitter in an outer bean), a limit of 40 requests at a time recovers in 0.4 to 0.6 s. Every call that arrived in the outage succeeds in the end, but slowly: p99 of the successful calls is 2.65 s. A circuit breaker recovers in 0.3 s and cuts the requests during the outage from 1702 to 134, but only 0.2% of those calls succeed.
- Jitter helps when calls arrive together: of 600 simultaneous calls, 100 succeed with immediate retries, 380 with backoff, 598 with backoff and jitter.
- With `@Retryable` and `@ConcurrencyLimit` on the same method, a call keeps its permit while it waits for the retry. This is what 7.1.1 does; the documentation does not promise it.

**16 Jackson 3.** `bin/lesson 16-jackson3`, about 12 s; needs JDK 11 and docker with the image `redis:8.10`. The same classes run on Boot 2.7.18 with Jackson 2.13.5 and on Boot 4.2.1 with Jackson 3.1.9.

- The JSON text changes without an error: `Date` ends in `Z` instead of `+00:00`, and an enum with its own `toString()` is written that way. Alphabetical order applies only to classes without a constructor that takes arguments; a record keeps its declaration order.
- `spring.jackson.use-jackson2-defaults=true` restores most of it, not all: `java.sql.Date`, a getter like `getIPhone()` and the old `@JsonSerialize` stay different, and a class with only an all-args constructor can no longer be read until `spring.jackson.mapper.detect-parameter-names=true` is added.
- One Redis, both versions, default generic serializers: 4.2 reads an old object as a `LinkedHashMap` without an error, 2.7 fails on a new one because `@class` is missing.
- Sharing the cache works while 4.2 keeps the old Jackson 2 serializers. JDK serialization also works both ways, except that JDK 11 cannot read the result of `Stream.toList()` from JDK 25.

**17 one instrumentation for metrics and traces.** `bin/lesson 17-observability`, needs Docker for Jaeger, about a minute. `LAB_CHECK=modern/target/modern.jar bin/lesson 17-observability` checks the exercise instead and needs the MySQL of `bin/up`.

- Three supplier calls on a plain virtual-thread executor turn one request into 4 traces, and nothing in the log says so. Wrapped with `ContextExecutorService` and a `ContextSnapshotFactory` it is 1 trace with 10 spans. The longest span is the incoming request (426 ms); the span with the most time of its own is the slow supplier (417 ms).
- Copying the MDC by hand looks right in the log before the call, but the suppliers still get other trace ids, and the id is gone from the log after the first call returns. The wrapper carries `traceId` and `spanId`; other MDC keys need their own accessor.
- 500 routes as a high-cardinality key make 1 timer, as a low-cardinality key 500 timers and 1500 Prometheus lines. Concatenated `RestClient` addresses stop at 100 timers, and after that even calls with a proper template are not counted.
- The default sampling kept 104 of 1000 calls while the metric counted all 1000. `management.observations.conventions=open-telemetry` renames the HTTP server metric and some JVM and CPU metrics; `http.client.requests` and `jdbc.query` keep their names.

**18 testing.** `bin/lock bin/lesson 18-testing`, about five minutes, needs Docker; `LAB_SMALL=1` runs every timing once. Numbers from one Mac and a very small application.

- An exception nobody handles: in a mock environment `MockMvc` throws, but `RestTestClient` returns 500 with the exception text as the body. Only a real port gives Boot's error JSON, so asserting that JSON in a mock environment is pointless.
- Five test classes with the same `@MockitoBean` share one context. Give the mock fields different names and there are five. Swapping the HTTP client makes no difference in time.
- A static `@Container` in a common base class breaks the second test class with `Connection refused`. As a `@Bean` with `@ServiceConnection`, both classes pass on one context and one container. Three classes with three different contexts take 21.3 s with a container each, 9.3 s when they share one static container that no test class stops.
- H2 in MySQL mode accepts `ABC` and `abc` under a unique key, reads the new value inside a running transaction, and shows no deadlock. MySQL 8.4 with `utf8mb4_unicode_ci` reports a duplicate, repeats the old value, and deadlocks.

**19 the server: Tomcat 11, virtual threads, HTTP/2.** `bin/lock bin/lesson 19-server`, about three and a half minutes; add `LAB_PART=45` for HTTP/2 and the `-Xmx` comparison, `LAB_SMALL=1` for a quick look. Numbers from one 10-core Mac, client and server on the same machine.

- 5,000 connections, each request waits 200 ms and holds no data: 939 requests/s with 200 platform threads, 24,538 with virtual threads, no failures and CPU to spare. With 200 KB per request memory comes first: 3,000 connections on `-Xmx512m` end in `OutOfMemoryError`, and a limit of 1,000 in flight still logs one and manages only 441/s.
- Live heap follows the requests in flight, not the kind of thread: at 3,000 connections with 200 KB each, 885 MB with 3,000 platform threads and 897 MB with virtual threads, and the ranges overlap. Requests that wait for a permit inside the controller cost memory too: 372 MB with 200 permits, against 124 MB with 200 platform threads.
- `threads.max=10`, `max-connections=20`, `accept-count=10`, 60 clients: 10 run, 10 wait for a thread, 10 wait in the kernel, 30 time out. With virtual threads 20 run and nobody waits for a thread; the other two limits still hold. Process memory follows `-Xmx`: 1,275 MB with 1 GB, 778 MB with 512 MB, for about 4% less throughput.
- HTTP/2 is not faster by itself: Tomcat runs 20 streams per connection at a time, so 100 requests of 200 ms take about 1,050 ms on one connection, against 231 ms with HTTP/1.1 on 100 connections. Raising `maxConcurrentStreamExecution` to 100 gives about 225 ms.

**20 API design.** `bin/lesson 20-api-design` runs the same bytecode on Boot 2.7.18 and 4.2.1, then the new features on 4.2.1.

- Two versions of one endpoint, request without a version: 400 by default, 1.0 with `default=1.0`, and silently the newest one, 2.0, with `required=false` and no default.
- With the version in a header, Spring adds no `Vary`: a small cache in the experiment hands the 1.0 answer to a client that asked for 2.0. A query parameter or a path segment does not have this problem, nor does the header once `Vary` is set by hand.
- With default settings only the trailing slash differs between 2.7 and 4.2: 200 became 404. An old service with `ant_path_matcher` also loses double slashes, and with suffix patterns `/airports/HKG.json` still answers 200 but the parameter changes from `HKG` to `HKG.json`.
- `UrlHandlerFilter.wrapRequest` keeps every tested client working. A 308 is followed only by the `RestClient.Builder` that Boot injects; `RestClient.create()` neither follows it nor throws.

**21 the JDK HttpClient, and what httpclient5 changes.** `bin/lock bin/lesson 21-jdk-httpclient`, a bit over two and a half minutes; `LAB_SMALL=1` for a quick look, `LAB_PART=1`, `2` or `3` for one part. `LAB_CHECK=modern/target/modern.jar bin/lesson 21-jdk-httpclient` checks the exercise instead and needs the MySQL of `bin/up`. Numbers from one 10-core Mac, client and server on the same machine.

- With `httpclient5` on the classpath, Boot 4.2.1 switches `RestClient` from the JDK client to Apache, and nothing in the start log says so. 2,000 calls of 50 ms from 200 virtual threads take 22,600 ms instead of 577 ms: the server never sees more than 5 at a time, and no call fails. Raising only the limit per route gives 4,620 ms, because the total of 25 is next; raising both gives 587 ms, and `spring.http.clients.imperative.factory=jdk` 588 ms.
- `jdk.httpclient.connectionPoolSize=10` does not limit concurrency: 100 requests at once still use 100 connections. It only limits the idle ones that are kept, so the next 100 requests open 90 new connections, against 0 by default.
- The server decides how many HTTP/2 streams are allowed. With 100 allowed, 150 requests at once on an open connection give 50 times `IOException: too many concurrent streams`; the client neither queues nor opens a second connection. `jdk.httpclient.maxstreams` does not help, a higher limit on the server does.
- 100 threads, each call waits 50 ms, Tomcat set to run 1,000 streams per connection instead of its default 20 (lesson 19): no difference was found between one HTTP/2 connection and 100 HTTP/1.1 connections. Without the wait HTTP/2 manages 0.59 times the requests per second, but the server then sees only 3 to 5 requests at a time, so this says something about small answers on one machine, not about HTTP/2 in general.

**22 RestClient: timeouts and requests to internal addresses.** `bin/lock bin/lesson 22-restclient`, about 70 seconds; `LAB_SMALL=1` runs every timing once. Numbers from one Mac, medians of 3 rounds, Spring Boot 4.2.1. `LAB_CHECK=modern/target/modern.jar bin/lesson 22-restclient` checks the exercise instead and needs the MySQL of `bin/up`.

- A read timeout of 1 s means three things. A body that arrives in pieces over 2.4 s is cut off after 1,004 ms by `RestClient` on the JDK client, which counts from sending the request until the body is closed. On Apache it succeeds after 2,490 ms, because only the gap between two reads counts. With `HttpRequest.timeout` of JDK 25 and no Spring it also succeeds, after 2,508 ms: that one ends at the response headers.
- On the JDK client, a timeout in the middle of the body is a plain `RestClientException`, not a `ResourceAccessException`, and there is no timeout exception among its causes. Not measured on Apache.
- 20 calls of 500 ms at once: 517 ms on the JDK client, 2,042 ms on Apache with its default of 5 connections per route, longer than both timeouts together and without an error. With the wait for a connection limited to 300 ms, 15 of the 20 fail.
- A handwritten check of the host text lets `[::1]`, `2130706433`, `0.0.0.0` and a name that resolves to an internal address through; with `InetAddressFilter.externalAddresses()` the internal service got no request in these cases. A redirect to an internal address is stopped too on 4.2.1, but followed on the JDK client with the HTTP module of 4.1.1 (CVE-2026-59410, affects 4.1.0 to 4.1.2, fixed in 4.1.3). `FilteredHostException` is not a `RestClientException`, and a filter bean does not apply to `RestClient.create()`.

**23 HTTP Service Client: declare an interface, configure it by group.** `bin/lesson 23-http-service-client`, about 16 seconds. Behaviour only, no timings compared. Spring Boot 4.2.1, spring-web 7.1.1, on the JDK client. `LAB_CHECK=modern/target/modern.jar bin/lesson 23-http-service-client` checks the exercise instead and needs the MySQL of `bin/up`.

- Settings of a group win over `spring.http.clients.*`, item by item. A `RestClientCustomizer` bean then replaces the address and the default header of the group, and a group configurer replaces both again. A configurer that sets a new request factory loses the read timeout of the group, even when the factory is built from the injected `HttpClientSettings`: those only hold the global values.
- A wrong group name or a missing `base-url` does not stop the start, and nothing is logged at WARN or above. The call throws `IllegalArgumentException: URI with undefined scheme`, which `catch (RestClientException)` does not catch, and no request is sent. With the address in the annotation and only the timeout in the group, a wrong group name is harder to notice: the call succeeds, just without the timeout.
- `null` for `@RequestParam`, `@PathVariable` or `@RequestBody` throws before anything is sent. With `required = false` or JSpecify's `@Nullable` the query parameter is left out, while a handwritten `uri("/q?from={from}", null)` sends `from=`.
- There is no generated source: the client is a JDK proxy with one interceptor, and `toString()` on it throws. Each group has its own HTTP client: three groups on one address use 3 connections for 6 calls one after another, one group with the same three interfaces uses 1.

**24 From Feign to HTTP Service Client: it compiles, but is the request still the same?** `bin/lesson 24-feign-migration`, about 30 seconds, needs JDK 11 as well. Behaviour only, no timings compared. The same calls from Feign on Boot 2.7.18 (JDK 11), Feign on Boot 4.2.1 (OpenFeign 5.1.1) and HTTP Service Client on Boot 4.2.1, recorded on a raw socket. `LAB_CHECK=modern bin/lesson 24-feign-migration` checks the exercise instead and needs neither a database nor Docker.

- Upgrading alone, with Feign kept: the old `feign.*` keys are ignored without an error. A timeout of 300 ms falls back to 10 s for connecting and 60 s for reading, and with `feign.circuitbreaker.enabled=true` the fallback no longer runs. `feign-httpclient` is ignored too, so a GET with a body is sent as POST by `HttpURLConnection`.
- Changing the client, with every annotation translated one to one: a `URI` parameter drops the path in the annotation, and together with `@RequestParam` it leaves a `+` in the value unencoded; a `UriBuilderFactory` parameter fixes both. `headers = "X-List=a,b,a"` is split into two headers and the repeated value is lost, and form parameters move from the URL into the body. A parameter without an annotation, or `null` for a query parameter or header, throws only when the method is called.
- `feign.Response` does not throw on 404 or 500, `ResponseEntity` does. An empty `defaultStatusHandler` in a group configurer restores the old behaviour, but for the whole group: a method that returns an object then gets one with only `null` fields on a 404.
- With Spring Cloud LoadBalancer, an address set in a group configurer is taken for a service name: `No instances available for 127.0.0.1`. In the `base-url` property it works. With Spring Cloud CircuitBreaker every group is wrapped without any annotation and shares one breaker, where Feign has one per method. Both have a time limit of 1 s by default, so an answer after 1.5 s ends in the fallback despite a read timeout of 5 s. `@Retryable(maxRetries = 2)` on the interface method sends 3 requests without a fallback and only 1 with one.

**25 HTTP faults: one supplier in trouble, and the whole search.** `bin/lock bin/lesson 25-http-faults`, about a minute and a half; `LAB_SMALL=1` for a quick look. One search asks three suppliers in parallel: 48 slots in total, read timeout 2 s, one retry, 3.5 s for the group. Numbers from one Mac, 3 rounds, 11 cases at the same time, load average 8.30 before and 30.54 after, so the milliseconds are affected. `LAB_CHECK=modern/target/modern.jar bin/lesson 25-http-faults` checks the exercise instead, adding `LAB_BLIND=1` shows five faults without naming them; both need the MySQL of `bin/up`.

- The group timeout keeps the search in time, not the sum of the other timeouts: one call can take 2 + 0.3 + 2 = 4.3 s, and waiting for a slot comes on top without a limit. A 503 after 1.9 s followed by silence takes 4,146 and 4,240 ms with 10 s for the group, 3,513 and 3,520 ms with 3.5 s. The slowest search in all 11 cases took 3,766 ms.
- One supplier does not answer, 48 shared slots. At a steady 60 searches per second the other two mostly get slower: the median of one of them is 2,854 to 2,950 ms, and 52 to 89 ms with 16 slots for each supplier; no difference was found in their success rate. With 200 searches in the same moment they succeed in only 96 and 95 of them, with 16 slots each in all 200.
- Splitting the slots does not make the search faster, its median stays at about 3.5 s. Split and with at most 300 ms of waiting for a slot it is 302 to 355 ms, but then only 96 of 200 searches at once succeed while everybody is healthy. The same limit on shared slots leaves the other two with 3 to 15%. Splitting has a price too: a healthy supplier that needs 500 ms moves the median from 504..569 to 1,243..1,589 ms.
- With one retry in the application, a supplier that answers 503 gets 2 requests from the JDK client and 4 from Apache, which retries a 503 by itself, POST included. When the peer closes the connection on a request, the JDK client sends a GET twice and a POST once. `http.client.requests` does not contain the wait for a slot, and a body that is too slow is counted with status 200.

**26 the four layers of JDBC.** `bin/lesson 26-jdbc-layers`, needs the MySQL of `bin/up` and a JDK 11 (`JAVA11_HOME`). Behaviour only, no timings. `LAB_CHECK=modern/target/modern.jar bin/lesson 26-jdbc-layers` checks the exercise instead.

- The specification stayed: `java.sql` and `javax.sql` have the same 74 types and 1443 members in JDK 11 and 25, and Connector/J 8.0.33, 8.4.0, 9.0.0 and 26.10.0 all report JDBC 4.2. The implementation changed in 9.0.0: `synchronized` methods plus `monitorenter` in the bytecode drop from 547 in 8.4.0 to 24, and 26.10.0 has the same counts. With 8.0.33 and 26.10.0 one query goes through the same classes and methods in Spring, the pool and the driver; line numbers were not compared.
- By default the driver puts the parameters into the SQL text and sends one `COM_QUERY`. With `useServerPrepStmts=true` alone every query is prepare, execute, close; only with `cachePrepStmts=true` as well do two queries share one prepare.
- HikariCP resets what was changed through JDBC methods: autocommit, read-only, isolation level, network timeout, and it rolls back an open insert. What was changed with SQL stays for the next borrower: isolation level, session and user variables, temporary tables. So does `setCatalog` when the pool has no catalog configured.
- After `set autocommit = 0` sent as SQL, the next borrower's `getAutoCommit()` says true while the server has 0. Its insert returns 1 row and is gone once the pool is closed, without an error.

**27 HikariCP 7 and the pool size.** `bin/lock bin/lesson 27-hikaricp`, about two and a half minutes, needs the MySQL of `bin/up`; `LAB_SMALL=1` only checks that the program works, its numbers mean nothing. `LAB_CHECK=modern/target/modern.jar bin/lesson 27-hikaricp` checks the exercise instead. Numbers from one 10-core Mac, client and database on the same machine, HikariCP 7.1.0, medians.

- 300 requests at once, SQL that only waits 50 ms: 3,191, 1,602 and 325 ms with a pool of 5, 10 and 50, close to 300 / pool x 50 ms. That is the time to drain a batch, not Little's law.
- The same with SQL that only computes: 765, 469 and 402 ms. The ranges of 10 and 50 overlap, so no difference, but a connection is held for 63.9 ms instead of 15.4. The queue probably moved from the pool into the database, where it looks like slow SQL.
- A steady 150 requests per second, each holding a connection for about 52 ms: Little's law says 7.5 busy connections for 50 ms of SQL, measured 7.6 to 8.1 with a pool of 10, and no timeouts. A pool of 5 can do only 100 per second; its queue keeps growing, so the share of timeouts depends on how long the test runs. The time a connection is held stays the same and shows nothing.
- The gauge `hikaricp.connections.pending` is cached for one second and read 0 during a queue in which the MXBean saw 60 waiting; the maximum of `hikaricp.connections.acquire`, taken over this queue and a second one like it, was 345 ms. After a query timeout 4.0.3 replaces the physical connection, 7.1.0 keeps it; that change came with 6.2.0, not 7.

**28 transactions and how long they hold a connection.** `bin/lock bin/lesson 28-tx-connection`, about three minutes, needs the MySQL of `bin/up`; `LAB_SMALL=1` only checks that the program works, its numbers mean nothing. `LAB_CHECK=modern/target/modern.jar bin/lesson 28-tx-connection` checks the exercise instead. Numbers from one 10-core Mac, client and database on the same machine, not idle (load average 12.17 before, 8.53 after), Spring Boot 4.2.1, medians of 3 rounds; the remote call is a sleep of 200 ms.

- A transaction that makes the remote call first and then runs one short SELECT, 300 requests at once, pool of 10: 6,520 ms with the default `spring.datasource.connection-fetch=eager`, 394 ms with `lazy`; with plain JDBC transactions 6,437 and 311 ms. For a single JPA request the connection is held for 208.97 ms instead of 7.34, while the SELECT alone takes 0.50 ms.
- With the SELECT first and the remote call after it, `lazy` does not help: 6,459 and 6,440 ms, the ranges overlap. Moving the remote call out of the transaction takes 366 ms without `lazy`; no difference was found between that and `lazy` with the remote call first.
- With `lazy`, a JPA transaction without SQL borrows nothing, also when it is read-only or has an isolation level or a timeout. `persist` with an auto-increment key borrows at once, with a key set by hand only at commit. In `afterCommit` the connection is still out, so moving the remote call there does not free it.
- When the pool is exhausted, eager fails with `CannotCreateTransactionException` before the method runs, so there is no remote call. With `lazy` the remote call has already been made, and the exception depends on the data access: `TransientDataAccessResourceException` from `JdbcTemplate`, `DataAccessResourceFailureException` from a Spring Data repository, and Hibernate's `JDBCConnectionException`, which is not a `DataAccessException`, from an `EntityManager` used directly.

**29 choosing data access: the same four tasks written four times.** `bin/lock bin/lesson 29-orm-choice`, about two minutes, needs the MySQL of `bin/up`. Spring Data JPA, Spring Data JDBC, `JdbcClient` and MyBatis share the tables, the data and the transaction boundaries. `LAB_CHECK=modern/target/modern.jar bin/lesson 29-orm-choice` checks the exercise instead.

- Changing the price of one offer out of five takes 9 SQL statements with Spring Data JDBC, 2 with JPA, 1 with `JdbcClient` and 1 with MyBatis. Spring Data JDBC deletes and reinserts all five rows: the ids stay, but a column that no class maps loses its value in all five, without an error.
- Before every write of MyBatis, Connector/J sends one more query that asks whether the session is read-only, because MyBatis calls `execute()`. Batch inserts of Spring Data JDBC and `JdbcClient` get one too.
- A wrong field name in JPQL or in a repository method name stops the application at startup. In hand-written SQL, whether native SQL in JPA, `@Query` of Spring Data JDBC, `JdbcClient` or MyBatis, it fails on the first call.
- One thread, local MySQL, a machine that was not idle (load average 7.67 to 8.41): that price change takes Spring Data JDBC 3.89 times as long as `JdbcClient`, which compares load, change and save with a single `UPDATE`. In everything else the ranges of the other three overlap with `JdbcClient`, so no difference was found.

**30 JPA core: entity states, flush, lazy loading, optimistic locking.** `bin/lesson 30-jpa-core`, needs the MySQL of `bin/up`; `LAB_SQL=1` also turns on Hibernate's own SQL log. `LAB_CHECK=modern/target/modern.jar bin/lesson 30-jpa-core` checks the exercise instead. Behaviour only, no timings. Spring Boot 4.2.1, Hibernate 7.4.18; every count is compared with the counters of the server.

- A setter on a managed entity is enough: the UPDATE goes out at commit, with or without `save()`, and it writes every mapped column. A value changed and changed back sends nothing. `save()` on a detached object copies all its fields, so a field left out becomes `NULL` without an error.
- Two transactions read the same row, one changes the price from 100 to 120, the other only the note. Without `@Version` both succeed and the price is back at 100. With `@Version` the second one fails at commit and the price stays 120, with the same number of statements.
- Setting an old version number on a managed entity does not stop a stale edit: it commits and the version goes from 1 to 2. Saving a detached object that carries the old version is rejected.
- A read-only transaction drops changes to loaded entities silently, even after `flush()`. The same read-only code called inside a writing transaction does write them.

**31 Spring Data JPA 4: fewer commands, and derived queries that are cached.** `bin/lock bin/lesson 31-data-jpa-4`, about two and a half minutes, needs the MySQL of `bin/up`; `LAB_SMALL=1` only checks that the program works. `LAB_OPTIONAL=1` runs AOT repositories and `open-in-view` instead, about 15 seconds. `LAB_CHECK=modern/target/modern.jar bin/lesson 31-data-jpa-4` checks the exercise. Numbers from one 10-core Mac, client and database on the same machine, load average 9.7 before and 16.9 after, medians.

- On Spring Boot 4.2.1, without an outer transaction the inherited `findById` sends 6 commands: read-only on, autocommit off, the select, commit, autocommit on, read-only off. Redeclared with `Propagation.SUPPORTS` it sends 1, and 200 virtual threads on a pool of 10 get 13,168.6 calls per second instead of 2,250.9. Inside a read-only transaction of the caller it is still 6. Fewer commands do not return the connection earlier: with `open-in-view` on, it stays in use until the request ends, with `SUPPORTS` too.
- Queries derived from method names, Boot 3.5.16 (Hibernate 6.6.53) against 4.0.11 (Hibernate 7.2.26), same JDK, H2, HikariCP and driver: 100 calls give 0 hits in Hibernate's query plan cache on 3.5 and 200 on 4.0, and a query allocates 27,313 against 10,730 bytes. On in-memory H2 the medians are 36.7 and 9.7 µs, but the values of 3.5 spread from 19.3 to 63.4, so take the factor of 3.79 as an order of magnitude.
- The Hibernate upgrade alone does not explain it. On 3.5, `hibernate.criteria.copy_tree=false` brings derived queries down to 10.0 µs; that is a diagnosis, not advice for production. On 4.0, a handwritten `CriteriaQuery` still has 0 hits and takes 2.94 times as long as `@Query`. Between the two versions no difference was found for `@Query`.
- On local MySQL no difference was found for derived queries: 549.0 µs on 3.5, 574.2 µs on 4.0, and the ranges overlap. The H2 numbers predict only 7%, less than the spread between rounds, so this neither confirms nor refutes the roughly 25% that the release notes give for a typical application.

**32 associations and dynamic queries: what the compiler catches, and how many statements are sent.** `bin/lesson 32-jpa-queries`, in-memory H2, nothing to start first. Behaviour only, no timings. `LAB_MYSQL=1` shows only the pagination part on the MySQL of `bin/up`; `LAB_CHECK=modern/target/modern.jar bin/lesson 32-jpa-queries` checks the exercise instead and needs that MySQL too. Spring Boot 4.2.1 (Hibernate 7.4.18), pagination also on 4.0.11 (Hibernate 7.2.26). The data is 10 quotes with 3 offers each.

- Rename a field together with its getter: `Sort.by(Fare::getPrice)`, `Expressions.get(from, Fare::getPrice)` and the static metamodel no longer compile, while `Sort.by("price")` and `from.get("price")` fail on the first call, and an optional condition that is not given does not fail at all. `PredicateSpecification` alone adds no check, `from.get("price")` compiles inside it too. Rename only the field and method references compile as well, because they follow the getter; the metamodel still fails to compile.
- Reading 10 quotes with their offers takes 11 statements, 1 with `join fetch`, `@EntityGraph` or a record projection, and 4 or 2 with `default_batch_fetch_size` 4 or 50. Fetching one `List` and one `Set` together gives no error, but every offer is in the list twice.
- A page of 2 quotes with a fetched collection: 7.4.18 puts the limit into a subquery and reads 6 rows, 7.2.26 reads all 30 and cuts the page in memory with warning HHH90003004. Ordered by a column of the offers, 7.4.18 does the same as 7.2.26, so `hibernate.query.fail_on_pagination_over_collection_fetch=true` is still worth setting.
- Two wrong results without an error. `@Query` with `left join fetch` that returns a `Page` reports a total of 30 instead of 10, on both versions; with `@EntityGraph` it is 10. A plain join that filters by the price of the offers, page of 2, returns 1 quote and a total of 1 where 2 match; with `exists` both are right.

**33 bulk writes: count the commands first.** `bin/lock bin/lesson 33-bulk-write`, about two and a half minutes, needs the MySQL of `bin/up`; `LAB_SMALL=1` only checks that the program works, its numbers mean nothing. It switches `local_infile` on while it runs and restores it afterwards. `LAB_CHECK=modern/target/modern.jar bin/lesson 33-bulk-write` checks the exercise instead. Numbers from one 10-core Mac, client and database on the same machine, Spring Framework 7.1.1, Connector/J 26.10.0, `innodb_flush_log_at_trx_commit=2` and no binlog, so a real server will give other numbers. Measured twice, because several variants dropped at once in one round of the first run, cause unknown; some dropped in the second run too. Load average 4.30 before and 13.48 after the first run, 10.79 and 12.52 for the second. Medians of 4 rounds; the slow variants write 5,000 rows, the fast ones 100,000.

- 1000 rows in one transaction, auto-increment key: 1003 commands row by row and with JPA `saveAll` (`batch_size=1000` does not help), 1004 with a `JdbcTemplate` batch, 5 once `rewriteBatchedStatements=true` is set. That setting alone takes the batch from 2,378 to 61,503 rows per second in the first run and from 2,389 to 60,630 in the second. Commands saved times one round trip gives 104% and 88% of the time saved, so it fits only as a rough estimate.
- The batch of `JdbcClient`, new in Spring 7.1, sends the same 5 commands as `JdbcTemplate`, and no difference in speed was found. It does not split: 5000 rows in one call are one INSERT, and `update()` returns 5000 times -2, so the sum is not a row count.
- `LOAD DATA LOCAL` into a temporary table, check, merge: comparing the row count and the warnings catches a duplicate key inside the file, a value that is too long, `abc` and an empty string in a number column. It misses an empty string in a nullable text column, and a key that is already in the target, which fails only at the merge. No difference was found between this flow and a JDBC batch with 4 threads; whether either of them beats one thread came out differently in the two runs.
- One bad row and no transaction: with the rewrite off, 999 of 1000 rows stay. With the rewrite on, 0 of 1000 stay, but if the batch is too big for one packet the driver splits it: with the packet limit of the driver lowered to 64 KB for this test, of 3000 rows the last 1364 stayed, all of them after the bad row. So use a transaction per batch, and do not resume from the number of rows in the table.
