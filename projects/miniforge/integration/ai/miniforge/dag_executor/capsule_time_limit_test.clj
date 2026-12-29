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
(ns ai.miniforge.dag-executor.capsule-time-limit-test
  "A real Podman capsule, acquired by the OCI executor under a run's
   deadline, stops itself by then (N11 §2.2): its keep-alive, PID 1,
   exits at the time limit, a command run in it after that fails, and
   release removes the container. Runs only where Podman and the minimal
   task image are already present: it never pulls or builds an image.
   Every podman command is bounded, so one that stalls fails the test
   instead of holding the suite."
  (:require
   [ai.miniforge.dag-executor.protocols.executor :as proto]
   [ai.miniforge.dag-executor.protocols.impl.runtime.images :as images]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli :as oci-cli]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.container :as container]
   [ai.miniforge.subprocess.interface :as subprocess]
   [babashka.fs :as fs]
   [cheshire.core :as json]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.time OffsetDateTime)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} image
  "The minimal task image (`runtime/images.edn` :minimal), used only when it
   is already present."
  (images/image :minimal))

(def ^{:stratum 0} limit-ms
  "The capsule's time limit: how far the run's deadline is from acquisition."
  2000)

(def ^{:stratum 0} margin-ms
  "How long past the limit PID 1 may take to exit: the runtime's stop and
   the poll's interval."
  5000)

(def ^{:stratum 0} command-timeout-ms
  "The longest one podman command may take; past it the command is stopped
   and read as failed."
  10000)

(def ^{:stratum 0} poll-interval-ms
  "How long the poll waits between two inspections."
  100)

(def ^{:stratum 0} stall-slack-ms
  "How far past its deadline a poll whose inspect stalls may end: the
   stalled command's stop."
  3000)

(defn- ^{:stratum 0} podman
  "The podman executable: MINIFORGE_TEST_PODMAN, else a usual install path."
  []
  (or (System/getenv "MINIFORGE_TEST_PODMAN")
      (some #(when (.canExecute (io/file %)) %)
            ["/opt/podman/bin/podman" "/usr/bin/podman" "/usr/local/bin/podman" "/opt/homebrew/bin/podman"])))

(defn- ^{:stratum 0} run-command
  "EXECUTABLE with ARGS, stopped once TIMEOUT-MS pass
   (`subprocess/run-bounded`): its result, with :exit -1 when the command
   did not exit by itself in time or could not start, so a stall reads as
   a failure."
  [timeout-ms executable & args]
  (let [result (subprocess/run-bounded (into [executable] args) {:timeout-ms timeout-ms})]
    (cond-> result
      (not= :exited (:outcome result)) (assoc :exit -1))))

(defn- ^{:stratum 0} state-of
  "The state an `inspect --format {{.State.Running}}` RESULT gives:
   :running, :stopped, or, when inspect failed or answered neither, the
   result, so a failure never reads as a stop."
  [{:keys [exit out] :as result}]
  (case (when (zero? exit) (str/trim out))
    "true"  :running
    "false" :stopped
    result))

(defn- ^{:stratum 0} ran-ms
  "How long PID 1 ran, in milliseconds, by the runtime's own record in an
   `inspect --format {{json .State}}` RESULT: from StartedAt to FinishedAt,
   both on the runtime's clock, which can differ from this host's. The
   result itself when inspect failed."
  [{:keys [exit out] :as result}]
  (if (zero? exit)
    (let [state    (json/parse-string out)
          epoch-ms #(.toEpochMilli (.toInstant (OffsetDateTime/parse (get state %))))]
      (- (epoch-ms "FinishedAt") (epoch-ms "StartedAt")))
    result))

(defn- ^{:stratum 0} failing-executable
  "A program that exits non-zero and prints nothing, standing in for a
   runtime command that failed."
  []
  (some #(when (.canExecute (io/file %)) %) ["/usr/bin/false" "/bin/false"]))

(defn- ^{:stratum 0} stalling-executable
  "A script, in a new temp directory, that ignores its arguments and sleeps
   a minute, standing in for a runtime command that stalls."
  []
  (let [script (fs/path (fs/create-temp-dir) "stall")]
    (spit (str script) "#!/bin/sh\nexec sleep 60\n")
    (fs/set-posix-file-permissions script "rwx------")
    (str script)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} image-present? [executable]
  (zero? (:exit (run-command command-timeout-ms executable "image" "exists" image))))

(defn- ^{:stratum 1} containers-named
  "The names of the containers, running or not, named NAME; nil when `ps`
   fails or stalls, so a failed listing never reads as none."
  [executable name]
  (let [{:keys [exit out]} (run-command command-timeout-ms executable
                                        "ps" "-a" "--filter" (str "name=^" name "$") "--format" "{{.Names}}")]
    (when (zero? exit)
      (vec (remove str/blank? (str/split-lines out))))))

(defn- ^{:stratum 1} run-ms
  "How long the container NAME's PID 1 ran, by the runtime's record
   (`ran-ms`)."
  [executable name]
  (ran-ms (run-command command-timeout-ms executable "inspect" "--format" "{{json .State}}" name)))

(defn- ^{:stratum 1} ms-until-stopped
  "Milliseconds from START-MS until the container NAME stops running,
   polling until DEADLINE-MS with each inspect given at most the time left:
   nil when it still runs then, with no command started past it, and the
   failed or stalled inspect's result when one fails."
  [executable name start-ms deadline-ms]
  (loop []
    (let [left (- deadline-ms (System/currentTimeMillis))]
      (when (pos? left)
        (let [state (state-of (run-command (min left command-timeout-ms) executable
                                           "inspect" "--format" "{{.State.Running}}" name))]
          (cond
            (= :stopped state)    (- (System/currentTimeMillis) start-ms)
            (not= :running state) state
            :else                 (do (Thread/sleep poll-interval-ms) (recur))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-podman-capsule-stops-itself-at-its-runs-deadline
  (let [executable (podman)]
    (if-not (and executable (image-present? executable))
      (println "SKIP capsule-time-limit-test: podman or" image "is not present")
      (let [executor    (oci-cli/create-oci-cli-executor {:runtime-kind :podman :executable executable :image image})
            task-id     (random-uuid)
            attempt     (container/new-attempt)
            name        (container/container-name-for task-id attempt)
            start-ms    (System/currentTimeMillis)
            ;; The attempt is fixed, so the capsule's name is known before the acquire, for the cleanup.
            acquired    (with-redefs [container/new-attempt (constantly attempt)]
                          (proto/acquire-environment! executor task-id {:workdir "/workspace" :trust-level :trusted
                                                                        :deadline-ms (+ start-ms limit-ms)}))
            acquired-ms (System/currentTimeMillis)
            env-id      (get-in acquired [:data :environment-id])]
        (try
          (when (is (:ok? acquired) (pr-str acquired))
            (testing "given a deadline 2 s away → PID 1 runs until the deadline by the runtime's record,
                      and has stopped by the limit plus the margin"
              ;; The keep-alive sleeps the time left at launch rounded up, so it ends no sooner.
              (let [stopped-ms (ms-until-stopped executable name start-ms (+ start-ms limit-ms margin-ms))
                    ran        (run-ms executable name)
                    least-ms   (- (+ start-ms limit-ms) acquired-ms)]
                (is (and (int? stopped-ms) (<= limit-ms stopped-ms (+ limit-ms margin-ms)))
                    (str name " stopped " (pr-str stopped-ms) " ms after acquisition; nil is still running"))
                ;; PID 1 started before acquisition returned, so reaching the deadline means running
                ;; at least from then to it. Both are durations, so the runtime's clock need not
                ;; match this host's.
                (is (and (int? ran) (<= least-ms ran))
                    (str name "'s PID 1 ran " (pr-str ran) " ms by the runtime's record; it started by "
                         (- acquired-ms start-ms) " ms into acquisition, so reaching the deadline takes "
                         least-ms " ms or more"))))
            (testing "given a command run after the limit → it fails, as the executor reports it"
              (let [result (proto/execute! executor env-id ["true"] {:timeout-ms 10000})]
                (is (not (and (:ok? result) (zero? (get-in result [:data :exit-code])))) (pr-str result))))
            (testing "given release → the stopped container, left until then, is removed"
              (is (= [name] (containers-named executable name)))
              (let [released (proto/release-environment! executor env-id)]
                (is (get-in released [:data :released?]) (pr-str released)))
              (is (= [] (containers-named executable name)))))
          (finally
            (when-not (= [] (containers-named executable name))
              (run-command command-timeout-ms executable "rm" "-f" name))))))))

(deftest ^{:stratum 2} test-a-failed-runtime-command-is-never-read-as-a-stop-or-a-removal
  (testing "given inspect and ps that fail with no output → the poll gives the failure, not a
            stop, and the listing gives nil, not none"
    (let [failing (failing-executable)
          now     (System/currentTimeMillis)]
      (is (map? (ms-until-stopped failing "absent" now (+ now command-timeout-ms))))
      (is (nil? (containers-named failing "absent")))))
  (testing "given a poll whose deadline has passed → it gives nil and starts no inspect"
    (let [now (System/currentTimeMillis)]
      (is (nil? (ms-until-stopped (failing-executable) "absent" now (dec now)))))))

(deftest ^{:stratum 2} test-a-stalled-inspect-ends-the-poll-by-its-deadline
  (testing "given an inspect that never answers → the poll gives its stopped result by the
            deadline plus the stall slack, not the command timeout"
    (let [stall    (stalling-executable)
          poll-ms  500
          start-ms (System/currentTimeMillis)]
      (try
        (let [result   (ms-until-stopped stall "absent" start-ms (+ start-ms poll-ms))
              taken-ms (- (System/currentTimeMillis) start-ms)]
          (is (= -1 (:exit result)) (pr-str result))
          (is (<= taken-ms (+ poll-ms stall-slack-ms)) (str "the poll took " taken-ms " ms")))
        (finally
          (fs/delete-tree (fs/parent stall)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.dag-executor.capsule-time-limit-test)
  :leave-this-here)
