<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(etl): a pin of the code that a process runs

## Layer

Base `etl`: two new namespaces, `etl.code-pin` and `etl.code-origin`. Nothing calls them yet, so `mf etl` behaves
as before. This is the lowest layer of the durable run (dewey 722). The run-ownership PR #3707 calls `code-pin`,
and the wiring PR after that calls #3707.

## Overview

`etl.code-pin` says which code a process runs, as data that a run can be pinned to. `loaded` is a hash of the
source of every loaded namespace and a hash of the archives on the classpath. `registered` names each function
that a run's context registers. #3707 pins both to a run, so that only the code that began a run goes on with it.
`etl.code-origin` says what a process can tell of where its code came from. Code that it cannot tell gets an
identity that no other process has.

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
      connector, gives another pin. An archive that the classpath names and that is gone is covered in 3.3.
   3. Cost: 1436 ms in a JVM with the classpath of `mf etl` that had loaded `etl.main`, for 856 sources and 120
      archives of 78.2 MiB. Read a second time, the archives took 67 ms and the sources 970 ms. A process pays it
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
   1. A function compiled at the top of a namespace, or a var that holds one, is known by its class name and the
      identity of its namespace's source file, when that file defined it; see 3.2. This does not depend on when
      the pin was first read.
   2. Any other function gets an identity that only that call knows: an anonymous function, one that another
      function made, one that no var of its name holds, one defined again at a REPL, and one whose namespace has
      no source file on the classpath, or whose namespace or own name has an underscore. #3707 refuses to resume
      a run that began with one, and lets it be replaced.
   3. A keyword that holds nothing names nothing. A registry that the context lacks is empty, so a context
      without the registry and one with an empty registry are named alike.
   4. The runner's built-in transforms are top-level functions. So a run of `mf etl`, which registers no other
      function, can be resumed.
3. `etl.code-origin` holds what a process can tell of where its code came from. The review of this PR found four
   gaps. The pin hashed each file as it was when the pin was read, which can be later than when the process
   loaded it. A function defined again at a REPL kept its class name and its file's hash. A file removed after
   its bytes were read passed as unchanged, because the JVM gives 0 as the write time of a file that is not
   there. And an archive that was gone when the pin was read was left out of it.
   1. `written-since?` says whether a file was written at or after the start of the process. The start is taken
      back to a whole second, for file systems that keep write times by the second. Such a source or archive may
      hold something else than the process loaded, so `code-pin` gives it an identity of that read alone. The pin
      of that process is then one that no other process has, and #3707 does not resume a run that began with it.
      A file's text is read before its write time, so a write after the read is seen. A file whose write time
      cannot be read, as one that is not there any more, counts as written. A source inside an archive is covered
      by the archive's own file.
   2. `defined-in` says which namespace's file defined a function. The var of the function's name must hold that
      very function, and must have been defined from the namespace's own source file. A function defined again
      at a REPL has a var that names another file, so `registered` gives it an identity of that call.
   3. `lost-archive?` says whether an entry of the classpath is named as an archive, with a name that ends in
      `.jar` in either case, and is not there. The process may have loaded classes from it before it went, and
      a later process would load them from another entry. So `code-pin` gives it an identity of that read alone.
      An entry that is not there under another name is left out, as before: it is taken for a directory that
      was never made. In a JVM with the classpath of `mf etl`, 16 of the 745 entries were not there, each a
      `resources` directory. An unknown identity for every one of them would let no run be resumed.
   4. In the JVM of the cost measurement above, no source and no archive was written since the start: 674
      sources were files in a directory and 182 were inside an archive. Two reads of the sources, of the
      archives and of the built-in transforms' names gave the same values.
   5. Not told. A file put back with a write time before the process's start passes as unchanged. An archive
      that is gone and whose name does not end in `.jar` is left out. A source file that is gone, when another
      file of the classpath has its path, is hashed as that other file. Of code evaluated at a REPL, only the
      registered function itself is told: a function that it calls and that was defined again, a `defmethod`
      and a protocol extension are not. Code evaluated under the name of the namespace's own file passes as
      that file's. `mf etl` starts a process of its own for each run and evaluates nothing at a REPL.

## Testing Plan

1. `code-origin-test`, new, five tests, in `bases/etl/test` (1 to 26 ms each):
   1. The source of a namespace with dashes in its name, kept in a `.cljc` file, is found under its path with
      underscores. A namespace with no file of the endings has none.
   2. The start of this process is at most a second before the JVM's own start time, on a whole second.
   3. A file written before a time is not written since it, as a file and as a URL. One written at the time or
      after it is. A source inside an archive never is. A file that is not there is, whatever the time. Without
      a time, the start of this process is used.
   4. A top-level function that its namespace's file defined is told to come from that namespace, with a dash
      in its name or without. A function defined again as at a REPL is not, nor is one that its var no longer
      holds, one that another function made, one that the compiler numbered, or one of a namespace without a
      source.
   5. An entry named `gone.jar` or `GONE.JAR` that is not there is a lost archive. One that is not there under
      another name is not, nor is an archive that is there.
2. `code-pin-test`, new, five tests, in `bases/etl/test` (1 to 64 ms each):
   1. A namespace with dashes in its name, kept in a `.cljc` file, is hashed from that file's text under its
      name. One kept in a `.clj` file is hashed as well. A file written since the process started gets another
      identity at each read; a source inside an archive does not. A namespace with no file of the endings gives
      nil. `code-pin-sample` is the `.cljc` namespace the tests need.
   2. The pin of a set of namespaces is the hash of their names and source hashes. One more namespace gives
      another pin. Namespaces without a source give nil.
   3. A file is named by its name and the SHA-256 of its bytes; the test's file holds the text `abc` and has a
      write time before the process started. Written since the start, it gets another identity at each read, as
      does an archive that is not there. Of a classpath with a directory, a file and an entry that is not there
      and is no archive, only the file is read. A file removed after its bytes were read, just before its write
      time is, does not get its digest.
   4. A pin has the hash of the sources and the hash of the archives. An archive with other bytes gives another
      pin. Without sources the pin is nil.
   5. A top-level function of a namespace with a source file, and its var, are known by the class and the file's
      hash at every read. A function that another function made, one that the compiler numbered and one whose
      namespace has no source file get another identity at each read, as does a function whose file was written
      since the process started. A keyword that holds nothing names nothing. A registry that the context lacks
      is empty, and a key that is no registry is left out.
3. `code-pin-integration-test`, new, one test, in `projects/data-foundry/test` because it reads this process's
   pin (1224 ms at the first read): the pin has a hash of the sources, and the hash of the archives on the
   test's classpath.
4. On the JVM the eleven tests (57 assertions) pass, each run twice.
5. I broke the two namespaces one place at a time, in 53 places, and ran the eleven tests on each. Every one fails
   a test. The run writes the two source files, so they count as written since the process started. Two more
   changes, of one docstring word in each namespace, fail no test: no test depends on the identity of a file
   that the run writes.
6. The closing comment blocks of `code-pin`, `code-origin` and `code-pin-sample` were evaluated on the JVM. The
   pin is a map of two hashes. `registered` gives `clojure.core/first` an identity of that call, since no var of
   its class's name holds it. `defined-in` tells that `clojure.string/join` comes from `clojure.string`.
   `lost-archive?` is true of `gone.jar`.
7. Not run here: the base's other tests. No existing namespace changes, and CI runs them.

## Deployment Plan

None. Nothing calls the new namespace.

## Related Issues/PRs

Part of #2424 (tracker #2421). Base: `main`; it depends on no open PR. #3707 depends on this one: its
`etl.runs/own!` reads `loaded` and calls `registered`.

## Checklist

- [x] `mf etl` behaves as before.
- [x] No network, credentials or private data.
