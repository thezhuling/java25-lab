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
