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
(ns ai.miniforge.workflow.workspace-fallback-notice-test
  "A worktree its executor made other than at its base is reported once
   the run has its environment: a warning and a :workspace/fallback event."
  (:require [ai.miniforge.dag-executor.interface :as dag]
            [ai.miniforge.event-stream.interface :as events]
            [ai.miniforge.logging.interface :as log]
            [ai.miniforge.workflow.boundary.environment :as boundary]
            [ai.miniforge.workflow.messages :as messages]
            [ai.miniforge.workflow.runner-environment :as environment]
            [clojure.test :refer [deftest is testing]]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} fallback
  {:kind :detached-head :base-ref "develop" :reason "fatal: invalid reference: develop"})

(defn- ^{:stratum 0} acquiring
  "dag/acquire-environment! whose worktree executor records FALLBACK
   (nil: none) and whose capsule reports closed egress. Each executor's
   env-config is added to CONFIGS."
  [fallback configs executor _task-id config]
  (swap! configs assoc executor config)
  (dag/ok {:environment-id (name executor) :workdir (name executor)
           :metadata (cond-> {:egress/open? false}
                       (and fallback (= :worktree executor)) (assoc :fallback fallback))}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} acquisition
  "Acquire a MODE environment whose worktree records FALLBACK; a publish
   throws FAILURE when there is one. Returns the record, or what its
   acquisition threw, the fallback warnings and events, the run id, what
   was released and each executor's env-config."
  [mode fallback failure]
  (let [sink (atom []) published (atom []) released (atom #{}) configs (atom {}) run-id (random-uuid)
        acquire #(environment/acquire-execution-environment!
                  :fixture-workflow {:execution-mode mode :event-stream (events/create-event-stream)
                                     :run-id run-id})]
    (with-redefs [environment/env-logger (log/create-logger {:min-level :debug :output #(swap! sink conj %)})
                  dag/create-executor-registry identity
                  dag/select-executor (fn [registry & _] (if (contains? registry :worktree) :worktree :capsule))
                  dag/executor-type identity
                  dag/acquire-environment! (partial acquiring fallback configs)
                  dag/release-environment! (fn [executor env-id] (swap! released conj [executor env-id]) (dag/ok {}))
                  boundary/head-sha (constantly nil)
                  events/publish! (fn [_stream event]
                                    (when failure (throw failure))
                                    (swap! published conj event))]
      {:acquired (try+ (acquire) (catch Object _ (:throwable &throw-context)))
       :warnings (filterv #(= :workflow/workspace-fallback (:log/event %)) @sink)
       :events (filterv #(= :workspace/fallback (:event/type %)) @published)
       :run-id run-id
       :released @released
       :configs @configs})))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-an-interrupted-fallback-report-releases-the-environment
  (testing "given a fallback report that is interrupted → the environment, and a
            governed run's host worktree, are released before the interrupt
            propagates, since the runner installs its own cleanup only after
            acquisition returns"
    (doseq [[mode released] [[:governed #{[:capsule "capsule"] [:worktree "worktree"]}]
                             [:local #{[:worktree "worktree"]}]]]
      (let [failure (InterruptedException. "fixture fallback report interruption")
            result (try (acquisition mode fallback failure)
                        (finally (Thread/interrupted)))]
        (is (identical? failure (:acquired result)) (str mode))
        (is (= released (:released result)) (str mode))))))

(deftest ^{:stratum 2} test-a-governed-run-reports-its-host-worktree-s-fallback
  (testing "given a governed run whose host worktree fell back → the capsule
            record carries the fallback, with one warning and one event"
    (let [{:keys [acquired warnings events run-id]} (acquisition :governed fallback nil)]
      (is (= fallback (:worktree-fallback acquired)))
      (is (= [[:warn (messages/t :env/workspace-fallback {:environment "worktree" :base-ref "develop"
                                                          :reason (:reason fallback)})]]
             (mapv (juxt :log/level :log/message) warnings)))
      (is (= [[run-id "worktree" fallback]]
             (mapv (juxt :workflow/id :workspace/environment-id :workspace/fallback) events))))))

(deftest ^{:stratum 2} test-a-local-run-reports-its-worktree-s-fallback
  (testing "given a local run whose worktree fell back → one warning and one event"
    (let [{:keys [acquired warnings events]} (acquisition :local fallback nil)]
      (is (= "worktree" (:environment-id acquired)))
      (is (= 1 (count warnings)))
      (is (= [["worktree" fallback]] (mapv (juxt :workspace/environment-id :workspace/fallback) events))))))

(deftest ^{:stratum 2} test-a-worktree-made-at-its-base-reports-nothing
  (testing "given a worktree made at its base, in either mode → no fallback, warning or event"
    (doseq [mode [:governed :local]]
      (let [{:keys [acquired warnings events]} (acquisition mode nil nil)]
        (is (not (contains? acquired :worktree-fallback)) (str mode))
        (is (= [] warnings) (str mode))
        (is (= [] events) (str mode))))))

(deftest ^{:stratum 2} test-the-worktree-executor-is-told-the-run-s-mode
  (testing "given either mode → the worktree executor's env-config carries it, so
            it can tell a governed run's placeholder worktree from a local run's"
    (doseq [mode [:governed :local]]
      (is (= mode (get-in (acquisition mode nil nil) [:configs :worktree :execution-mode]))
          (str mode)))))
