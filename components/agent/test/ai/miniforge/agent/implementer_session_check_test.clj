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
(ns ai.miniforge.agent.implementer-session-check-test
  "An implementer turn that the context's :execution/session-check-fn
   stops after its session reads nothing the session wrote: no file
   collection, which runs git, no recovery session, and an error that
   carries what the check returned. Any non-nil result stops it, `false`
   included; the check runs once per session; a recovery session it
   stops ends the turn with that error, whatever the recovery submitted.
   After a failed call, the error's message is still the stop's, and no
   timeout of the call is left for the phase to retry as one."
  (:require
   [ai.miniforge.agent.artifact-session :as artifact-session]
   [ai.miniforge.agent.budget :as budget]
   [ai.miniforge.agent.file-artifacts :as file-artifacts]
   [ai.miniforge.agent.implementer :as implementer]
   [ai.miniforge.agent.submission-recovery :as submission-recovery]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.repo-index.interface :as messages]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} session
  "An artifact session map with an empty pre-session snapshot."
  {:dir "/tmp/miniforge-artifact-test"
   :mcp-config-path "/tmp/miniforge-artifact-test/mcp-config.json"
   :artifact-path "/tmp/miniforge-artifact-test/artifact.edn"
   :pre-session-snapshot {:untracked #{} :modified #{} :deleted #{} :added #{}}})

(defn- ^{:stratum 0} checks!
  "A session check returning `results` in order, one per call, and the
   atom counting its calls."
  [& results]
  (let [calls (atom 0)]
    [(fn [] (nth results (dec (swap! calls inc)) nil)) calls]))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} turn!
  "One implementer turn whose session answers with prose and no
   artifact, with `check` as :execution/session-check-fn and a recovery
   session returning `recovery` (nil by default). `primary` replaces the
   session's LLM response. Returns [result steps]: the collection and
   recovery steps that ran."
  [check & [recovery primary]]
  (let [steps (atom [])
        step (fn [k] (fn [& _] (swap! steps conj k) nil))
        [logger _] (log/collecting-logger {:min-level :trace})]
    (with-redefs [artifact-session/create-session! (constantly session)
                  artifact-session/write-mcp-config! identity
                  artifact-session/read-artifact (constantly nil)
                  artifact-session/read-context-misses (constantly nil)
                  artifact-session/cleanup-session! (constantly nil)
                  budget/resolve-cost-budget-usd (constantly 1.0)
                  llm/chat (constantly (or primary {:success true :content "I would rename foo." :tokens 1
                                                    :cost-usd 0.0 :tools-called []}))
                  llm/success? :success
                  llm/get-content :content
                  file-artifacts/collect-worktree-files (step :collect-worktree)
                  file-artifacts/collect-written-files (step :collect-written)
                  submission-recovery/run-recovery-session (fn [& _] (swap! steps conj :recovery) recovery)]
      [(@#'implementer/invoke-with-llm nil "prompt" "system" {}
                                       {:execution/session-check-fn check} nil logger [] {})
       @steps])))

(deftest ^{:stratum 1} the-check-is-called-after-the-session-test
  (testing "a check that stops the turn only once the session has run: the turn stops, nothing collected, no recovery"
    (let [ran? (atom false)
          steps (atom [])
          step (fn [k] (fn [& _] (swap! steps conj k) nil))
          [logger _] (log/collecting-logger {:min-level :trace})
          result (with-redefs [artifact-session/create-session! (constantly session)
                               artifact-session/write-mcp-config! identity
                               artifact-session/read-artifact (constantly nil)
                               artifact-session/read-context-misses (constantly nil)
                               artifact-session/cleanup-session! (constantly nil)
                               budget/resolve-cost-budget-usd (constantly 1.0)
                               llm/chat (fn [& _]
                                          (reset! ran? true)
                                          {:success true :content "I would rename foo." :tokens 1
                                           :cost-usd 0.0 :tools-called []})
                               llm/success? :success
                               llm/get-content :content
                               file-artifacts/collect-worktree-files (step :collect-worktree)
                               file-artifacts/collect-written-files (step :collect-written)
                               submission-recovery/run-recovery-session (step :recovery)]
                   (@#'implementer/invoke-with-llm nil "prompt" "system" {}
                                                   {:execution/session-check-fn #(when @ran? {:changed ["core.fsmonitor"]})}
                                                   nil logger [] {}))]
      (is (true? @ran?))
      (is (= [] @steps))
      (is (= {:changed ["core.fsmonitor"]} (get-in result [:error :data :session-check]))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} stopped-turn-reads-nothing-test
  (testing "a check that stops the turn: nothing collected, no recovery, an error with the check's result"
    (let [[result steps] (turn! (constantly {:changed ["core.fsmonitor"]}))]
      (is (= [] steps))
      (is (= :error (:status result)))
      (is (= (messages/t :error/session-stopped) (get-in result [:error :message])))
      (is (= {:changed ["core.fsmonitor"]} (get-in result [:error :data :session-check])))))
  (testing "a check that lets it go on: the files are collected and the prose-only turn gets a recovery session"
    (is (= #{:collect-worktree :collect-written :recovery}
           (set (second (turn! (constantly nil)))))))
  (testing "false stops the turn too"
    (let [[result steps] (turn! (constantly false))]
      (is (= [] steps))
      (is (= (messages/t :error/session-stopped) (get-in result [:error :message])))
      (is (false? (get-in result [:error :data :session-check]))))))

(deftest ^{:stratum 2} the-check-runs-once-per-session-test
  (testing "a refusal then nil: the primary session stops the turn, and the check runs once"
    (let [[check calls] (checks! {:changed ["a"]} nil)
          [result steps] (turn! check)]
      (is (= [] steps))
      (is (= 1 @calls))
      (is (= :session-check (get-in result [:error :data :implementer/stopped-by])))
      (is (= {:changed ["a"]} (get-in result [:error :data :session-check])))))
  (testing "nil then a refusal: the recovery session stops the turn, and nothing is collected after it"
    (let [[check calls] (checks! nil {:changed ["b"]})
          [result steps] (turn! check)]
      (is (= :recovery (last steps)))
      (is (= 2 @calls))
      (is (= :session-check (get-in result [:error :data :implementer/stopped-by])))
      (is (= {:changed ["b"]} (get-in result [:error :data :session-check]))))))

(deftest ^{:stratum 2} a-stopped-recovery-that-submits-code-is-refused-test
  (doseq [stop [{:changed ["c"]} false]]
    (testing (str "the recovery session submits a valid artifact, then the check returns " (pr-str stop)
                  ": the result is the stop error, with both turns' tokens")
      (let [[check _] (checks! nil stop)
            code {:code/id (random-uuid)
                  :code/files [{:path "src/a.clj" :content "(ns a)" :action :create}]}
            [result steps] (turn! check {:llm-result {:success true :content "Done." :tokens 2 :cost-usd 0.5}
                                         :artifact code
                                         :session-mode :host
                                         :pre-session-snapshot (:pre-session-snapshot session)})]
        (is (= :recovery (last steps)))
        (is (= :error (:status result)))
        (is (= (messages/t :error/session-stopped) (get-in result [:error :message])))
        (is (= stop (get-in result [:error :data :session-check])))
        (is (nil? (:output result)))
        (is (= 3 (get-in result [:metrics :tokens])) "1 from the primary turn, 2 from the recovery")
        (is (= 0.5 (get-in result [:metrics :cost-usd])) "the recovery's cost, the primary's being 0.0")))))

(deftest ^{:stratum 2} a-stop-outranks-a-max-turns-cut-test
  (let [cut {:success true :content "I ran out of turns." :tokens 1 :cost-usd 0.0 :tools-called []
             :stop-reason "max_turns" :num-turns 40}]
    (testing "the primary session is cut at max turns, then stopped: the stop error, not a cut the phase retries"
      (let [[check _] (checks! {:changed ["e"]})
            [result steps] (turn! check nil cut)]
        (is (= [] steps))
        (is (= (messages/t :error/session-stopped) (get-in result [:error :message])))
        (is (nil? (get-in result [:error :data :implementer/cut-by])))))
    (testing "the recovery session is cut at max turns, then stopped: the stop error, nothing collected after it"
      (let [[check _] (checks! nil {:changed ["f"]})
            [result steps] (turn! check {:llm-result (assoc cut :tokens 2)
                                         :session-mode :host
                                         :pre-session-snapshot (:pre-session-snapshot session)})]
        (is (= :recovery (last steps)))
        (is (= (messages/t :error/session-stopped) (get-in result [:error :message])))
        (is (= {:changed ["f"]} (get-in result [:error :data :session-check])))))))

(deftest ^{:stratum 2} a-stop-after-a-failed-call-reports-the-stop-test
  (doseq [[label results steps] [["the primary session" [{:changed ["d"]}] []]
                                 ["the recovery session" [nil {:changed ["d"]}] [:recovery]]]
          [type timeout] [["cli_error" nil] ["adaptive_timeout" {:type :stream-idle}]]]
    (testing (str "the call fails with a recoverable " type ", then the check stops " label
                  ": the error is the stop, the failure stays in :data, and no timeout")
      (let [[check calls] (apply checks! results)
            failed {:success false :content "I would rename foo." :tokens 1 :cost-usd 0.0
                    :error (cond-> {:type type :message "the CLI exited 1" :stdout "I would rename foo."}
                             timeout (assoc :timeout timeout))}
            [result ran] (turn! check nil failed)]
        (is (= (count results) @calls))
        (is (= steps (filterv #{:recovery} ran)))
        (is (= (messages/t :error/session-stopped) (get-in result [:error :message])))
        (is (= {:changed ["d"]} (get-in result [:error :data :session-check])))
        (is (= type (get-in result [:error :data :type])))
        (is (nil? (get-in result [:error :data :timeout])))))))
