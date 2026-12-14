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
(ns ai.miniforge.phase-software-factory.implement-retry-test
  "The implement phase's in-place retries: the attempt count and last error
   an attempt carries to the next, so the phase's `:budget :iterations`
   binds, the network drop and backend timeout retried without curating
   the attempt's files or ending on a gate denial of them, and a failed
   call that wrote nothing left uncurated."
  (:require
   [clojure.test :refer [deftest testing is use-fixtures]]
   [ai.miniforge.agent.interface :as agent]
   [ai.miniforge.phase.interface :as phase]
   [ai.miniforge.phase.loader :as loader]
   [ai.miniforge.phase-software-factory.implement :as implement]
   [ai.miniforge.phase-software-factory.implement-context :as impl-context]
   [ai.miniforge.phase-software-factory.implement-result :as implement-result]
   [ai.miniforge.response.interface :as response]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} base-context
  "A minimal execution context with a plan result."
  {:execution/id (random-uuid)
   :execution/environment-id (random-uuid)
   :execution/worktree-path "/tmp/test-worktree"
   :execution/input {:description "Test implementation"
                     :title "Add feature"
                     :intent "testing"}
   :execution/metrics {:tokens 0 :duration-ms 0}
   :execution/phase-results {:plan {:result {:status :success
                                             :output {:plan/tasks []}}}}})

(def ^{:stratum 0} budget
  "The implement phase's default `:budget :iterations`."
  (get-in implement/default-config [:budget :iterations]))

(def ^{:stratum 0} stale-reference-denial
  [{:gate :stale-references
    :errors [{:message "'old-name' still referenced"}]}])

(defn ^{:stratum 0} plain-agent-error
  "An implementer error carrying no infra signal."
  [_ _ _]
  (response/error "Agent returned an unparseable answer"))

(defn ^{:stratum 0} wrote-nothing-error
  "The implementer's error for a failed call whose session wrote nothing."
  [message]
  (response/error message {:data {:implementer/wrote-nothing? true}}))

(def ^{:stratum 0} short-elapsed-ms
  "An elapsed time whose digits hold no HTTP status code."
  1000)

(defn ^{:stratum 0} timeout-error
  "The implementer error for a timeout of `type` after `elapsed-ms`, its
   message as the llm client's `format-timeout-error` writes it."
  [type elapsed-ms]
  (let [reason {:type type :message "no output" :elapsed-ms elapsed-ms}
        message (format "Adaptive timeout: no output (type: %s, elapsed: %dms)"
                        (name type) elapsed-ms)]
    (response/error message {:data {:timeout reason}})))

(defn ^{:stratum 0} echo-curator
  [{:keys [implementer-result]}]
  implementer-result)

(defn ^{:stratum 0} partial-files-curator
  [_]
  (response/success {:code/files [{:path "src/core.clj"
                                   :content "(ns core"
                                   :action :create}]}))

(defn ^{:stratum 0} no-files-curator
  [_]
  (response/error "No files written to environment"
                  {:data {:code :curator/no-files-written}}))

(defn ^{:stratum 0} recording-invoke
  "`invoke-fn`, recording into `task-atom` the task it was given."
  [task-atom invoke-fn]
  (fn [implementer task agent-ctx]
    (reset! task-atom task)
    (invoke-fn implementer task agent-ctx)))

(defn ^{:stratum 0} flagging-curator
  "`curate-fn`, setting `called?` when it is called."
  [called? curate-fn]
  (fn [request]
    (reset! called? true)
    (curate-fn request)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} infra-timeouts
  "Implementer errors for a network drop and each backend timeout type."
  {:network-drop (timeout-error :network-drop short-elapsed-ms)
   :stream-idle (timeout-error :stream-idle short-elapsed-ms)
   :stagnation (timeout-error :stagnation short-elapsed-ms)
   :hard-limit (timeout-error :hard-limit short-elapsed-ms)})

(def ^{:stratum 1} curators-by-disk
  "The curator's answer with partial files on disk, and with none."
  {"partial files" partial-files-curator
   "no files" no-files-curator})

(defn ^{:stratum 1} run-attempt
  "Run one implement attempt (enter, then leave) on `ctx` with the agent
   answering `invoke-fn` and the curator answering `curate-fn`. Returns
   [entered left task] where `task` is what the agent was given."
  [ctx invoke-fn curate-fn]
  (let [task (atom nil)]
    (with-redefs [agent/create-implementer (constantly {:type :mock-implementer})
                  agent/invoke (recording-invoke task invoke-fn)
                  agent/curate-implement-output curate-fn]
      (let [interceptor (phase/get-phase-interceptor {:phase :implement})
            entered ((:enter interceptor) (assoc ctx :phase-config {:phase :implement}))
            left ((:leave interceptor) entered)]
        [entered left @task]))))

(defn ^{:stratum 1} after-attempt
  "`base-context` after an implement attempt that ended with `status`,
   recorded as the workflow records it."
  [status iterations last-error]
  (assoc-in base-context [:execution/phase-results :implement]
            {:name :implement
             :status status
             :iterations iterations
             :last-error last-error}))

(defn ^{:stratum 1} at-leave
  "`base-context` as leave-implement sees attempt `iterations` that ended
   with agent `result`, its phase map merged with `extra`."
  [result iterations extra]
  (let [phase-map (merge {:name :implement
                          :agent :implementer
                          :status :running
                          :iterations iterations
                          :budget {:iterations budget}
                          :result result}
                         extra)]
    (assoc base-context :phase phase-map)))

(deftest ^{:stratum 1} a-retry-task-is-numbered-as-its-attempt-test
  (testing "given a first attempt → no retry section"
    (is (not (contains? (:task (implement/build-implement-task base-context))
                        :task/prior-attempts))))
  (testing "given a second attempt → numbered 2, with the prior error"
    (let [ctx (assoc base-context :phase {:iterations 2 :last-error "drop"})
          prior (:task/prior-attempts (:task (implement/build-implement-task ctx)))]
      (is (= 2 (:attempt-number prior)))
      (is (= "drop" (:prior-error prior))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} only-a-retrying-attempt-hands-on-its-count-test
  (testing "given a prior :retrying attempt → its count and error under :phase"
    (is (= {:iterations 2 :last-error "drop"}
           (:phase (impl-context/with-prior-retry-state (after-attempt :retrying 2 "drop"))))))
  (testing "given a prior attempt that did not end :retrying → ctx unchanged"
    (doseq [ctx [(after-attempt :failed budget "drop")
                 (after-attempt :completed 2 nil)
                 base-context]]
      (is (= ctx (impl-context/with-prior-retry-state ctx))))))

(deftest ^{:stratum 2} an-attempt-continues-the-prior-attempts-count-test
  (testing "given a first attempt that errs → :retrying as attempt 2"
    (let [[_ left task] (run-attempt base-context plain-agent-error echo-curator)]
      (is (nil? (:task/prior-attempts task)))
      (is (= :retrying (get-in left [:phase :status])))
      (is (= 2 (get-in left [:phase :iterations])))))
  (testing "given a retry that errs → the count continues and the agent is told why"
    (let [[entered left task] (run-attempt (after-attempt :retrying 2 "drop")
                                           plain-agent-error echo-curator)]
      (is (= 2 (get-in entered [:phase :iterations])))
      (is (= {:attempt-number 2 :prior-error "drop"}
             (select-keys (:task/prior-attempts task) [:attempt-number :prior-error])))
      (is (= :retrying (get-in left [:phase :status])))
      (is (= 3 (get-in left [:phase :iterations])))))
  (testing "given the attempt at the default budget errs → the phase fails"
    (let [[_ left] (run-attempt (after-attempt :retrying budget "drop")
                                plain-agent-error echo-curator)]
      (is (= :failed (get-in left [:phase :status]))))))

(deftest ^{:stratum 2} only-an-errored-infra-timeout-skips-curation-test
  (testing "given an error or a thrown failure carrying a timeout → true"
    (doseq [result (vals infra-timeouts)]
      (is (implement-result/infra-timeout-in-result? result))
      (is (implement-result/infra-timeout-in-result?
           (response/failure (get-in result [:error :message]))))))
  (testing "given a success, or an error without a timeout → false"
    (is (not (implement-result/infra-timeout-in-result?
              (assoc (response/success {}) :timeout {:type :stream-idle}))))
    (is (not (implement-result/infra-timeout-in-result?
              (plain-agent-error nil nil nil))))))

(deftest ^{:stratum 2} an-infra-timeout-is-retried-without-curating-it-test
  (doseq [[type result] infra-timeouts
          [on-disk curate] curators-by-disk]
    (testing (str "given " type " with " on-disk " on disk → :retrying, uncurated")
      (let [curated? (atom false)
            [entered left] (run-attempt base-context
                                        (constantly result)
                                        (flagging-curator curated? curate))]
        (is (false? @curated?))
        (is (response/error? (get-in entered [:phase :result])))
        (is (not (get-in entered [:phase :result :degraded-handoff?])))
        (is (= :retrying (get-in left [:phase :status])))
        (is (nil? (get-in left [:phase :verdict])))))))

(deftest ^{:stratum 2} a-failed-call-that-wrote-nothing-is-not-curated-test
  (doseq [[on-disk curate] curators-by-disk]
    (testing (str "given " on-disk " in the task's tree → the agent's error stands, uncurated")
      (let [curated? (atom false)
            [entered] (run-attempt base-context
                                   (constantly (wrote-nothing-error "Agent call failed"))
                                   (flagging-curator curated? curate))]
        (is (false? @curated?))
        (is (= "Agent call failed" (get-in entered [:phase :result :error :message])))
        (is (not (get-in entered [:phase :result :degraded-handoff?]))))))
  (testing "given a rate-limit notice → :failed as rate-limited, not as an empty diff"
    (let [[_ left] (run-attempt base-context
                                (constantly (wrote-nothing-error "429 Too Many Requests"))
                                no-files-curator)]
      (is (= :failed (get-in left [:phase :status])))
      (is (= :implement/rate-limited (get-in left [:phase :verdict]))))))

(deftest ^{:stratum 2} a-rate-limited-network-drop-fails-without-retrying-test
  (testing "given a 429 marked as a network drop → :failed as rate-limited"
    (let [result (response/error "429 Too Many Requests (type: network-drop)"
                                 {:data {:timeout {:type :network-drop}}})
          left (implement/leave-implement (at-leave result 1 {}))]
      (is (= :failed (get-in left [:phase :status])))
      (is (= :implement/rate-limited (get-in left [:phase :verdict]))))))

(deftest ^{:stratum 2} an-elapsed-time-is-not-read-as-a-rate-limit-code-test
  (doseq [elapsed-ms [360429 1503000]]
    (testing (str "given a timeout after " elapsed-ms "ms → :retrying, not rate-limited")
      (let [left (implement/leave-implement
                  (at-leave (timeout-error :stream-idle elapsed-ms) 1 {}))]
        (is (= :retrying (get-in left [:phase :status])))
        (is (nil? (get-in left [:phase :verdict])))))))

(deftest ^{:stratum 2} a-gate-denied-infra-timeout-is-retried-within-budget-test
  (doseq [[type verdict] {:network-drop :implement/network-dropped
                          :stream-idle :implement/backend-timeout
                          :hard-limit :implement/backend-timeout}]
    (testing (str "given " type " denied by gates with budget left → :retrying")
      (let [left (implement/leave-implement
                  (at-leave (type infra-timeouts) 1
                            {:phase/status :failed :phase/gate-errors stale-reference-denial}))]
        (is (= :retrying (get-in left [:phase :status])))
        (is (nil? (get-in left [:phase :verdict])))))
    (testing (str "given " type " denied by gates at the budget → " verdict)
      (let [left (implement/leave-implement
                  (at-leave (type infra-timeouts) budget
                            {:phase/status :failed :phase/gate-errors stale-reference-denial}))]
        (is (= :failed (get-in left [:phase :status])))
        (is (= verdict (get-in left [:phase :verdict]))))))
  (testing "given a gate denial of any other error → :failed"
    (let [left (implement/leave-implement
                (at-leave (plain-agent-error nil nil nil) 1
                          {:phase/status :failed :phase/gate-errors stale-reference-denial}))]
      (is (= :failed (get-in left [:phase :status]))))))

;------------------------------------------------------------------------------ Fixtures
(use-fixtures :each
  (fn [f]
    (phase/reset-phase-loader!)
    (try
      (binding [loader/phase-loader-config-resource "config/phase/test-support-namespaces.edn"]
        (f))
      (finally
        (phase/reset-phase-loader!)))))
