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
