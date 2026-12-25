;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.event-stream.interrupted-file-sink-integration-test
  "The file sink writes an event published on an interrupted thread, and the
   thread stays interrupted, whether the write succeeds or fails."
  (:require [ai.miniforge.event-stream.sinks.file :as file-sink]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [try+]])
  (:import [java.io File StringWriter PrintWriter]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} with-events-dir
  "Call `f` with a new temporary directory, removed afterwards."
  [f]
  (let [dir (.toFile (Files/createTempDirectory "mf-interrupted-sink-" (make-array FileAttribute 0)))]
    (try (f dir)
         (finally (doseq [file (reverse (file-seq dir))] (Files/deleteIfExists (.toPath ^File file)))))))

(defn- ^{:stratum 0} fixture-event
  "An event whose id has its low 64 bits zero, the shape of the stream's
   snowflake ids, so its file name depends only on the event and
   `event-file-path` names the file the sink writes."
  []
  {:event/type :workflow/started
   :event/id (java.util.UUID. (.getMostSignificantBits (random-uuid)) 0)
   :event/timestamp (java.util.Date.)
   :event/version "1.0.0"
   :event/sequence-number 0
   :workflow/id (random-uuid)
   :message "fixture event"})

(defn- ^{:stratum 0} interrupt! []
  (.interrupt (Thread/currentThread)))

(defn- ^{:stratum 0} outcome-and-flag
  "Call `before!`, then `f`. Returns [what `f` returned or threw, whether the
   thread was interrupted after it]; reading the flag clears it."
  [before! f]
  (before!)
  (let [outcome (try+ (f) (catch Object _ (:throwable &throw-context)))]
    [outcome (Thread/interrupted)]))

(defn- ^{:stratum 0} with-err
  "Call `f` with `*err*` written to `writer`."
  [^StringWriter writer f]
  (binding [*err* (PrintWriter. writer)]
    (f)))

(defn- ^{:stratum 0} occupied-target!
  "Put a non-empty directory where the sink would write `event`'s file, so
   the sink's rename fails for a reason other than an interrupt."
  [dir event]
  (let [target (file-sink/event-file-path (str dir) (:workflow/id event) event)]
    (.mkdirs ^File target)
    (spit (io/file target "occupant") "fixture")
    target))

(defn- ^{:stratum 0} written? [x]
  (and (instance? File x) (.isFile ^File x)))

(defn- ^{:stratum 0} temporaries [^File dir]
  (filter #(str/starts-with? (.getName ^File %) ".es-") (file-seq dir)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-interrupted-sink [^File dir]
  (let [sink (file-sink/file-sink {:base-dir (str dir)})
        held (fixture-event)
        clear (fixture-event)
        refused (fixture-event)
        target (occupied-target! dir refused)
        errors (StringWriter.)
        [held-file held-flag?] (outcome-and-flag interrupt! (partial sink held))
        [clear-file clear-flag?] (outcome-and-flag (constantly nil) (partial sink clear))
        [failure refused-flag?] (with-err errors (partial outcome-and-flag interrupt! (partial sink refused)))]
    (is (written? held-file) "an event published on an interrupted thread has its file")
    (is (true? held-flag?) "and the thread is still interrupted")
    (is (written? clear-file))
    (is (false? clear-flag?) "a thread not interrupted is not left interrupted")
    (is (instance? Throwable failure) "a write that fails for another reason still fails")
    (is (true? refused-flag?) "and the thread is still interrupted")
    (is (str/includes? (str errors) "Event sink write failed"))
    (is (.isFile (io/file target "occupant")) "the occupied target is left as it was")
    (is (empty? (temporaries dir)) "no temporary file is left")))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} the-file-sink-writes-on-an-interrupted-thread-and-keeps-the-interrupt-test
  (with-events-dir check-interrupted-sink))

(comment
  (clojure.test/run-tests 'ai.miniforge.event-stream.interrupted-file-sink-integration-test))
