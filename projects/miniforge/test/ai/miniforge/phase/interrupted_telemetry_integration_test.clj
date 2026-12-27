;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase.interrupted-telemetry-integration-test
  "A failed phase's telemetry, published on an interrupted thread, reaches
   the file sink, and the thread stays interrupted."
  (:require [ai.miniforge.event-stream.interface :as es]
            [ai.miniforge.event-stream.sinks.file :as file-sink]
            [ai.miniforge.interrupt-test-support :as support]
            [ai.miniforge.phase.interface :as phase]
            [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]])
  (:import [java.io File]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} emit-failed-release!
  "Publish what a failed release phase publishes: its agent's completion,
   then its milestone's failure."
  [ctx]
  (phase/emit-agent-completed! ctx :release :releaser {:success? false})
  (phase/emit-phase-milestone! ctx :release {:outcome :failure :error {:message "git push was interrupted"}}))

(defn- ^{:stratum 0} event-files [^File dir]
  (filter #(.isFile ^File %) (file-seq dir)))

(defn- ^{:stratum 0} has-file? [files event]
  (boolean (some #(str/includes? (.getName ^File %) (str (:event/id event))) files)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-failed-release-events [^File dir]
  (let [stream (es/create-event-stream {:sinks [(file-sink/file-sink {:base-dir (str dir)})]})
        ctx {:event-stream stream :execution/id (random-uuid)}
        [outcome flag?] (support/outcome-and-flag support/interrupt! (partial emit-failed-release! ctx))
        events (es/get-events stream {:workflow-id (:execution/id ctx)})
        files (event-files dir)]
    (is (not (instance? Throwable outcome)) "publishing throws nothing")
    (is (true? flag?) "the thread is still interrupted")
    (is (= 2 (count events)) "the agent's completion and the milestone's failure")
    (is (= (count events) (count files)) "each event has one file")
    (is (every? (partial has-file? files) events))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} a-failed-phase-on-an-interrupted-thread-writes-its-event-files-test
  (fs/with-temp-dir [dir {:prefix "mf-interrupted-telemetry-"}]
    (check-failed-release-events (fs/file dir))))

(comment
  (clojure.test/run-tests 'ai.miniforge.phase.interrupted-telemetry-integration-test))
