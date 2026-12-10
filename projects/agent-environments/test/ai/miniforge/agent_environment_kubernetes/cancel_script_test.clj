;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.agent-environment-kubernetes.cancel-script-test
  "The cancel script run by a real shell over a fake process table: which
   entries it spares and which keep it from reporting that nothing runs.
   Fake ids lie above every kernel's pid ceiling, so its kill reaches nothing."
  (:require
   [ai.miniforge.agent-environment-kubernetes.provider :as provider]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)
   (java.util.concurrent TimeUnit)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} leader-id
  "A thread-group leader's id, above every kernel's pid ceiling."
  "999999990")

(def ^{:stratum 0} worker-id
  "A second thread in the leader's group."
  "999999991")

(def ^{:stratum 0} keep-alive-id "1")

(def ^{:stratum 0} run-limit-ms
  "Bound on one run: the script sleeps a second between its two passes."
  15000)

(defn- ^{:stratum 0} stat-line
  "A /proc stat line for `id` in `state`, parented by PID 1."
  [id state]
  (str id " (worker) " state " 1 " id " " id " 0 -1"))

(defn- ^{:stratum 0} fake-root []
  (str (Files/createTempDirectory "fake-proc" (make-array FileAttribute 0))))

(defn- ^{:stratum 0} listed!
  "An entry at `path` under `root` with no status file in it."
  [root path]
  (.mkdirs (io/file root path)))

(defn- ^{:stratum 0} put! [root path text]
  (let [f (io/file root path)]
    (io/make-parents f)
    (spit f text)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} exit-of
  "The script's exit status over the table at `root`, or nil past the limit."
  [root]
  (let [proc (.start (ProcessBuilder. ^java.util.List ["sh" "-c" provider/cancel-script "sh" root]))]
    (when (.waitFor proc run-limit-ms TimeUnit/MILLISECONDS) (.exitValue proc))))

(defn- ^{:stratum 1} table
  "A fake process table holding process `id` in `state`, with `threads`,
   each `[tid state]`, listed under its task directory; none lists no
   task directory at all."
  [id state threads]
  (let [root (fake-root)]
    (put! root (str id "/stat") (stat-line id state))
    (doseq [[tid thread-state] threads]
      (put! root (str id "/task/" tid "/stat") (stat-line tid thread-state)))
    root))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-zombie-is-spared-only-when-its-whole-group-exited
  (testing "given a leader that exited while a worker thread runs → still running"
    (is (= provider/still-running-exit (exit-of (table leader-id "Z" [[leader-id "Z"] [worker-id "S"]])))))
  (testing "given a zombie whose threads all exited → spared"
    (is (= 0 (exit-of (table leader-id "Z" [[leader-id "Z"] [worker-id "Z"]])))))
  (testing "given a zombie whose threads cannot be listed → not spared"
    (is (= provider/still-running-exit (exit-of (table leader-id "Z" []))))))

(deftest ^{:stratum 2} test-a-running-process-keeps-cancel-from-applying-but-the-keep-alive-does-not
  (testing "given a running process → still running"
    (is (= provider/still-running-exit (exit-of (table leader-id "S" [[leader-id "S"]])))))
  (testing "given only the keep-alive → nothing left"
    (is (= 0 (exit-of (table keep-alive-id "S" [[keep-alive-id "S"]]))))))

(deftest ^{:stratum 2} test-an-entry-still-listed-but-unreadable-is-not-spared
  (testing "given a zombie leader with a listed thread whose status cannot be read → still running"
    (let [root (table leader-id "Z" [[leader-id "Z"]])]
      (listed! root (str leader-id "/task/" worker-id))
      (is (= provider/still-running-exit (exit-of root)))))
  (testing "given a listed process whose status cannot be read → still running"
    (let [root (fake-root)]
      (listed! root leader-id)
      (is (= provider/still-running-exit (exit-of root))))))
