;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.event-stream.interrupted-file-sink-integration-test
  "The file sink writes an event published on an interrupted thread, and the
   thread stays interrupted, whether the write succeeds or fails."
  (:require [ai.miniforge.event-stream.sinks.file :as file-sink]
            [ai.miniforge.interrupt-test-support :as support]
            [babashka.fs :as fs]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]])
  (:import [java.io File StringWriter PrintWriter]))

;------------------------------------------------------------------------------ Layer 0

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

(defn- ^{:stratum 0} with-err
  "Call `f` with `*err*` written to `writer`."
  [^StringWriter writer f]
  (binding [*err* (PrintWriter. writer)]
    (f)))

(defn- ^{:stratum 0} occupy!
  "Put a non-empty directory where the sink would write `event`'s file, so
   the sink's rename fails for a reason other than an interrupt. Returns the
   event's workflow directory."
  [^File dir event]
  (let [target (file-sink/event-file-path (str dir) (:workflow/id event) event)]
    (.mkdirs ^File target)
    (spit (io/file target "occupant") "fixture")
    (.getParentFile ^File target)))

(defn- ^{:stratum 0} written? [x]
  (and (instance? File x) (.isFile ^File x)))

(defn- ^{:stratum 0} entry-names
  "Names of everything under `dir`, relative to it."
  [^File dir]
  (set (map #(str (.relativize (.toPath dir) (.toPath ^File %))) (rest (file-seq dir)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-interrupted-sink [^File dir]
  (let [sink (file-sink/file-sink {:base-dir (str dir)})
        errors (StringWriter.)
        interrupted (partial support/outcome-and-flag support/interrupt!)
        uninterrupted (partial support/outcome-and-flag (constantly nil))
        refused (fixture-event)
        occupied (fixture-event)
        refused-dir (occupy! dir refused)
        occupied-dir (occupy! dir occupied)
        before (mapv entry-names [refused-dir occupied-dir])
        [held-file held-flag?] (interrupted (partial sink (fixture-event)))
        [clear-file clear-flag?] (uninterrupted (partial sink (fixture-event)))
        [failure refused-flag?] (with-err errors (partial interrupted (partial sink refused)))
        [clear-failure clear-failure-flag?] (with-err errors (partial uninterrupted (partial sink occupied)))]
    (is (written? held-file) "an event published on an interrupted thread has its file")
    (is (true? held-flag?) "and the thread is still interrupted")
    (is (written? clear-file))
    (is (false? clear-flag?) "a thread not interrupted is not left interrupted")
    (is (instance? Throwable clear-failure) "an occupied file name alone fails the write")
    (is (false? clear-failure-flag?))
    (is (instance? Throwable failure) "a write that fails on an interrupted thread still fails")
    (is (true? refused-flag?) "and the thread is still interrupted")
    (is (not (str/blank? (str errors))) "the sink prints a warning")
    (is (= before (mapv entry-names [refused-dir occupied-dir]))
        "each occupying directory is left as it was, with no temporary file beside it")))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} the-file-sink-writes-on-an-interrupted-thread-and-keeps-the-interrupt-test
  (fs/with-temp-dir [dir {:prefix "mf-interrupted-sink-"}]
    (check-interrupted-sink (fs/file dir))))

(comment
  (clojure.test/run-tests 'ai.miniforge.event-stream.interrupted-file-sink-integration-test))
