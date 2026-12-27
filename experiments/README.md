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
