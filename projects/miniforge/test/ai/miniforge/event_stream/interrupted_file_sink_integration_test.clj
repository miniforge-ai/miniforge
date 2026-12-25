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
  (let [id (java.util.UUID. (.getMostSignificantBits (random-uuid)) 0)
        workflow-id (random-uuid)
        timestamp (java.util.Date.)]
    {:event/type :workflow/started
     :event/id id
     :event/timestamp timestamp
     :event/version "1.0.0"
     :event/sequence-number 0
     :workflow/id workflow-id
     :message "fixture event"}))

(defn- ^{:stratum 0} printed
  "Call `f`; returns [what it returned, what it wrote to `*err*`]."
  [f]
  (let [writer (StringWriter.)
        result (binding [*err* (PrintWriter. writer)] (f))]
    [result (str writer)]))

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

(defn- ^{:stratum 1} check-writes [sink]
  (let [[held-file held-flag?] (support/outcome-and-flag support/interrupt! (partial sink (fixture-event)))
        [clear-file clear-flag?] (support/outcome-and-flag (constantly nil) (partial sink (fixture-event)))]
    (is (written? held-file) "an event published on an interrupted thread has its file")
    (is (true? held-flag?) "and the thread is still interrupted")
    (is (written? clear-file))
    (is (false? clear-flag?) "a thread not interrupted is not left interrupted")))

(defn- ^{:stratum 1} check-failed-write
  "A write to an occupied file name, after `before!`, fails, prints the sink's
   warning, leaves the occupying directory as it was with no temporary file
   beside it, and leaves the thread interrupted exactly when `interrupted?`."
  [^File dir sink before! interrupted?]
  (let [event (fixture-event)
        event-dir (occupy! dir event)
        entries (entry-names event-dir)
        [[failure flag?] warning] (printed (partial support/outcome-and-flag before! (partial sink event)))]
    (is (instance? Throwable failure) "the occupied file name fails the write")
    (is (= interrupted? flag?))
    (is (not (str/blank? warning)) "the sink prints a warning")
    (is (= entries (entry-names event-dir)) "the occupying directory is unchanged, with no temporary file")))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} the-file-sink-writes-on-an-interrupted-thread-and-keeps-the-interrupt-test
  (fs/with-temp-dir [dir {:prefix "mf-interrupted-sink-"}]
    (let [sink (file-sink/file-sink {:base-dir (str dir)})]
      (check-writes sink)
      (check-failed-write (fs/file dir) sink (constantly nil) false)
      (check-failed-write (fs/file dir) sink support/interrupt! true))))

(comment
  (clojure.test/run-tests 'ai.miniforge.event-stream.interrupted-file-sink-integration-test))
