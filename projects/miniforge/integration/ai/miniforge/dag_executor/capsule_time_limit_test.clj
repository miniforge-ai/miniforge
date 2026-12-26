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
   task image are already present: it never pulls or builds an image."
  (:require
   [ai.miniforge.dag-executor.protocols.executor :as proto]
   [ai.miniforge.dag-executor.protocols.impl.runtime.images :as images]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli :as oci-cli]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.container :as container]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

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

(defn- ^{:stratum 0} podman
  "The podman executable: MINIFORGE_TEST_PODMAN, else a usual install path."
  []
  (or (System/getenv "MINIFORGE_TEST_PODMAN")
      (some #(when (.canExecute (io/file %)) %)
            ["/opt/podman/bin/podman" "/usr/bin/podman" "/usr/local/bin/podman" "/opt/homebrew/bin/podman"])))

(defn- ^{:stratum 0} running?
  "Whether the container NAME is running; false once it has exited or is gone."
  [executable name]
  (= "true" (str/trim (:out (shell/sh executable "inspect" "--format" "{{.State.Running}}" name)))))

(defn- ^{:stratum 0} containers-named
  "The names of the containers, running or not, named NAME."
  [executable name]
  (->> (:out (shell/sh executable "ps" "-a" "--filter" (str "name=^" name "$") "--format" "{{.Names}}"))
       str/split-lines
       (remove str/blank?)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} image-present? [executable]
  (zero? (:exit (shell/sh executable "image" "exists" image))))

(defn- ^{:stratum 1} ms-until-stopped
  "Milliseconds from START-MS until the container NAME stops running,
   polling until DEADLINE-MS; nil when it still runs then."
  [executable name start-ms deadline-ms]
  (loop []
    (cond
      (not (running? executable name)) (- (System/currentTimeMillis) start-ms)
      (< (System/currentTimeMillis) deadline-ms) (do (Thread/sleep 100) (recur))
      :else nil)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-podman-capsule-stops-itself-at-its-runs-deadline
  (let [executable (podman)]
    (if-not (and executable (image-present? executable))
      (println "SKIP capsule-time-limit-test: podman or" image "is not present")
      (let [executor (oci-cli/create-oci-cli-executor {:runtime-kind :podman :executable executable :image image})
            task-id  (random-uuid)
            name     (container/container-name-for task-id)
            start-ms (System/currentTimeMillis)
            acquired (proto/acquire-environment! executor task-id {:workdir "/workspace" :trust-level :trusted
                                                                  :deadline-ms (+ start-ms limit-ms)})
            env-id   (get-in acquired [:data :environment-id])]
        (try
          (when (is (:ok? acquired) (pr-str acquired))
            (testing "given a deadline 2 s away → PID 1 exits by the limit plus the margin"
              (let [stopped-ms (ms-until-stopped executable name start-ms (+ start-ms limit-ms margin-ms))]
                (is (some? stopped-ms) (str name " still running " (+ limit-ms margin-ms) " ms after acquisition"))))
            (testing "given a command run after the limit → it fails, as the executor reports it"
              (let [result (proto/execute! executor env-id ["true"] {:timeout-ms 10000})]
                (is (not (and (:ok? result) (zero? (get-in result [:data :exit-code])))) (pr-str result))))
            (testing "given release → the stopped container, left until then, is removed"
              (is (= [name] (containers-named executable name)))
              (proto/release-environment! executor env-id)
              (is (empty? (containers-named executable name)))))
          (finally
            (when (seq (containers-named executable name))
              (shell/sh executable "rm" "-f" name))))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.dag-executor.capsule-time-limit-test)
  :leave-this-here)
