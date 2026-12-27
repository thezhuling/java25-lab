# Lessons 03 onwards

Each line is something the experiment prints. `P1`, `P2`, ... in the output are predictions that were written down before the first run.

**03 gatherers and smaller language features.** `bin/lesson 03-gatherers`

- `windowFixed` + `limit` reads 20 elements where collect-then-loop reads 1000. A hand-written iterator loop is just as lazy; a gatherer is the reusable form.
- An integrator that may stop by itself must use `Integrator.of`. With `ofGreedy` the compiler says nothing and the result is wrong: 400 elements instead of 4.
- A combiner on a gatherer that emits while it reads gives duplicates, but only in a parallel stream.
- A field assigned before `super(...)` is visible to the overridden method the parent constructor calls; assigned after, it is still null.
