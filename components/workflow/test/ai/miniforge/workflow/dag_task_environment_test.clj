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
(ns ai.miniforge.workflow.dag-task-environment-test
  "A DAG task's sub-workflow takes the run's execution mode, executor
   config, runtime config and repository URL (`task-sub-opts`), so it
   acquires its own environment the way the run did. The runtime is faked:
   the executor registry records the config it is built from, and
   acquisition stops there. The clock is fixed at `now`."
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.clock.interface :as clock]
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.workflow.dag-sub-workflow :as sut]
   [ai.miniforge.workflow.runner-defaults :as defaults]
   [ai.miniforge.workflow.runner-environment :as env]
   [ai.miniforge.workflow.runner-preparation :as prep]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private governed-run-opts
  ;; A governed run's opts after it acquired its own capsule.
  {:execution-mode  :governed
   :executor-config {:docker {:image "docker.io/example/task:latest"}}
   :runtime-config  {:runtime-kind :podman}
   :repo-url        "https://github.com/example/repo.git"
   :executor        ::run-executor
   :environment-id  "run-env"
   :worktree-path   "/run/worktree"
   :repo-path       "."})

(def ^{:stratum 0} ^:private now
  "The fixed clock's epoch millisecond."
  1000000)

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} own-deadline
  "The deadline a governed task started at `now` gives itself: its
   workflow sets no limit, so the runner default's."
  []
  (+ now (* 1000 (defaults/governed-time-limit-seconds))))

(defn- ^{:stratum 1} acquire-task-environment
  "Acquire the environment of a DAG task of a run with `run-opts`, with
   governed execution required or not. Returns {:sub-opts :registry
   :repo-url :refused}: the task's opts, the config its executor registry
   was built from (nil when none was built), the repository URL its
   acquisition was given, and the anomaly category of a refusal. The run's
   input is `run-input`, empty when not given, and its time limit
   `run-time-limit`, none when not given."
  [run-opts governed-required? & [run-input run-time-limit]]
  (let [sub-opts (sut/task-sub-opts (cond-> {:execution/opts run-opts :execution/input (or run-input {})}
                                      run-time-limit (assoc :execution/time-limit run-time-limit)))
        seen     (atom nil)
        given    (atom nil)
        acquire! env/acquire-execution-environment!
        fns      {:create-registry (fn [cfg] (reset! seen cfg) (throw (ex-info "stop" {:anomaly/category ::stop})))}]
    (with-redefs [clock/now-ms                          (constantly now)
                  config/user-config-requires-governed? (constantly governed-required?)
                  env/dag-executor-fns                  (constantly fns)
                  env/acquire-execution-environment!    (fn [id opts] (reset! given opts) (acquire! id opts))]
      (let [refused (try+
                      (prep/acquire-environment {:workflow/id :task-a} {} sub-opts)
                      nil
                      (catch map? anomaly
                        (:anomaly/category anomaly)))]
        {:sub-opts sub-opts
         :registry @seen
         :repo-url (:repo-url @given)
         :refused  (when-not (= ::stop refused) refused)}))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-governed-run-s-task-acquires-a-governed-environment
  (testing "given a governed run → its task's executor registry is the
            run's governed one: its image and runtime kind, the task's
            deadline, and no host worktree slot"
    (let [{:keys [sub-opts registry repo-url refused]} (acquire-task-environment governed-run-opts false)]
      (is (nil? refused))
      (is (= {:docker {:image        "docker.io/example/task:latest"
                       :runtime-kind :podman
                       :deadline-ms  (own-deadline)}}
             registry))
      (is (= :governed (:execution-mode sub-opts)))
      (testing "given the same → the run's repository, which the capsule's workspace is cloned from"
        (is (= (:repo-url governed-run-opts) repo-url)))
      (testing "given the same → not the run's own capsule"
        (is (not-any? #(contains? sub-opts %) [:executor :environment-id :worktree-path]))))
    (testing "given a run with its repository only in its input → the task's
              capsule clones that one, as the run's did; given one in both →
              the run's opts win"
      (let [url      "https://github.com/example/input-only.git"
            in-input (acquire-task-environment (dissoc governed-run-opts :repo-url) false {:repo-url url})
            in-both  (acquire-task-environment governed-run-opts false {:repo-url url})]
        (is (= url (:repo-url in-input)))
        (is (= (:repo-url governed-run-opts) (:repo-url in-both)))))))

(deftest ^{:stratum 2} test-a-governed-task-keeps-the-parents-earlier-deadline
  (testing "given a governed run whose deadline is 60 s away → its task's
            capsule gets that deadline, not the later one of its own"
    (let [parent-deadline (+ now 60000)
          {:keys [registry refused]} (acquire-task-environment
                                      governed-run-opts false {}
                                      {:time-limit-ms 60000 :deadline-ms parent-deadline})]
      (is (nil? refused))
      (is (= parent-deadline (get-in registry [:docker :deadline-ms])))
      (is (< parent-deadline (own-deadline))))))

(deftest ^{:stratum 2} test-a-local-run-s-task-stays-local
  (testing "given a run that is not governed → its task gets a host worktree registry"
    (doseq [run-opts [{:repo-path "."} {:execution-mode :local :repo-path "."}]]
      (let [{:keys [registry refused]} (acquire-task-environment run-opts false)]
        (is (nil? refused) (pr-str run-opts))
        (is (= {:worktree {}} registry) (pr-str run-opts))))))

(deftest ^{:stratum 2} test-a-governed-run-s-task-is-not-refused-when-governed-is-required
  (testing "given governed execution required → a governed run's task goes
            on to acquire, and a local run's task is refused as before"
    (let [governed (acquire-task-environment governed-run-opts true)
          local    (acquire-task-environment {:repo-path "."} true)]
      (is (nil? (:refused governed)))
      (is (some? (:registry governed)))
      (is (= :anomalies/forbidden (:refused local)))
      (is (nil? (:registry local)) "refused before any registry is built"))))
