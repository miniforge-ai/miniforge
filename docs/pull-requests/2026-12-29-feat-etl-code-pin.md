<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(etl): a pin of the code that a process runs

## Layer

Base `etl`: one new namespace, `etl.code-pin`. Nothing calls it yet, so `mf etl` behaves as before. This is the
lowest layer of the durable run (dewey 722). The run-ownership PR #3707 calls it, and the wiring PR after that
calls #3707.

## Overview

`etl.code-pin` says which code a process runs, as data that a run can be pinned to. `loaded` is a hash of the
source of every loaded namespace and a hash of the archives on the classpath. `registered` names each function
that a run's context registers. #3707 pins both to a run, so that only the code that began a run goes on with it.

## Motivation

Part of #2424, which asks that a resume pins the implementation and refuses to read a run's state another way.
The run-ownership PR #3707 had a pin of the loaded sources only. Its review found two gaps: the jar of a Java
library could change while no source did, and a caller could register another function under the same keyword.
Closing them took that PR past the PR size limit. So the pin is this PR of its own, and #3707 goes on top of it.

## Changes in Detail

1. `etl.code-pin/loaded` is a delay of the process's pin, a map of two hashes. It is nil when no namespace has a
   source.
   1. `:code/sources` is the hash of the sources of all loaded namespaces, by namespace name: the `.clj` or `.cljc`
      file of each on the classpath.
   2. `:code/archives` is the hash of the name and the SHA-256 of each file on the classpath, in the classpath's
      order. A library's jar is such a file. So another jar of a Java library, as Apache POI's for the Excel
      connector, gives another pin.
   3. Cost: 1030 ms in a JVM with the classpath of `mf etl` that had loaded `etl.main`, for 825 sources and 120
      archives of 78.2 MiB. Read a second time, the archives took 57 ms and the sources 830 ms. A process pays it
      once, at its first run.
   4. Limit: the pin covers what is loaded when it is first read. Two processes that had loaded different
      namespaces by then have different pins, and the second is refused the resume. In the sources of the etl
      base and of the 57 components of the `data-foundry` project, one place calls `require` at run time,
      `phase.loader`. The JVM that had loaded `etl.main` had not loaded it. A library that loads a namespace
      at run time, before the pin is read, in one process and not in the other would have this effect; I know
      of none on this path.
   5. Not pinned: class files and data files in a directory of the classpath, which is covered only through the
      Clojure sources loaded from it; the JDK; and an archive that a process adds after it started.
2. `etl.code-pin/registered` names each function that a run's context registers under `:transforms` and
   `:spawn-fns`, the two registries that a plan names functions from by keyword.
   1. A function that `defn` made at the top of a namespace, or a var that holds one, is known by its class name
      and the hash of its namespace's source file. This does not depend on when the pin was first read.
   2. Any other function gets an identity that only that call knows: an anonymous function, one that another
      function made, one whose class the compiler numbered, and one whose namespace has no source file on the
      classpath or has an underscore in its own name. #3707 refuses to resume a run that began with one, and
      lets it be replaced.
   3. A keyword that holds nothing names nothing. A registry that the context lacks is empty, so a context
      without the registry and one with an empty registry are named alike.
   4. The runner's built-in transforms are top-level functions. So a run of `mf etl`, which registers no other
      function, can be resumed.

## Testing Plan

1. `code-pin-test`, new, five tests, in `bases/etl/test` (1 to 27 ms each):
   1. A namespace with dashes in its name, kept in a `.cljc` file, is hashed from that file's text under its
      name. One kept in a `.clj` file is hashed as well. One with no file of the endings gives nil.
      `code-pin-sample` is the `.cljc` namespace the test needs.
   2. The pin of a set of namespaces is the hash of their names and source hashes. One more namespace gives
      another pin. Namespaces without a source give nil.
   3. A file is named by its name and the SHA-256 of its bytes; the test's file holds the text `abc`. Of a
      classpath with a directory, a file and an entry that is not there, only the file is read.
   4. A pin has the hash of the sources and the hash of the archives. An archive with other bytes gives another
      pin. Without sources the pin is nil.
   5. A top-level function of a namespace with a source file, and its var, are known by the class and the file's
      hash at every read. A function that another function made, one that the compiler numbered and one whose
      namespace has no source file get another identity at each read. A keyword that holds nothing names
      nothing. A registry that the context lacks is empty, and a key that is no registry is left out.
2. `code-pin-integration-test`, new, one test, in `projects/data-foundry/test` because it reads this process's
   pin (1263 ms at the first read): the pin has a hash of the sources, and the hash of the archives on the test's classpath.
3. On the JVM the six tests (26 assertions) pass, each run twice.
4. I broke the namespace one place at a time, in 29 places, and ran the six tests on each. Every one fails a
   test.
5. The closing comment blocks of `code-pin` and of `code-pin-sample` were evaluated on the JVM. The pin is a map
   of two hashes. `registered` gives `clojure.core/first` an identity of that call, since the compiler numbered
   its class.
6. Not run here: the base's other tests. No existing namespace changes, and CI runs them.

## Deployment Plan

None. Nothing calls the new namespace.

## Related Issues/PRs

Part of #2424 (tracker #2421). Base: `main`; it depends on no open PR. #3707 depends on this one: its
`etl.runs/own!` reads `loaded` and calls `registered`.

## Checklist

- [x] `mf etl` behaves as before.
- [x] No network, credentials or private data.
