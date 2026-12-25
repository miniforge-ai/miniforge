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
(ns ai.miniforge.phase-software-factory.implement-test
  "Unit tests for the implement phase interceptor.
  
  Tests artifact creation, validation, and error handling."
  (:require
   [clojure.test :refer [deftest testing is use-fixtures]]
   [clojure.string :as str]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.phase-software-factory.implement :as implement]
   [ai.miniforge.phase-software-factory.implement-context :as impl-context]
   [ai.miniforge.phase-software-factory.implement-result :as implement-result]
   [ai.miniforge.phase-software-factory.messages :as messages]
   [ai.miniforge.phase.interface :as phase]
   [ai.miniforge.phase.loader :as loader]
   [ai.miniforge.agent.interface :as agent]
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.response.interface :as response]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} phase-test-config-resource
  "config/phase/test-support-namespaces.edn")

(def ^{:stratum 0} submit-mention
  "The word `submit` in any case, as text naming the removed submit tool
   spells it; `submission` does not match."
  #"(?i)\bsubmit\b")

(defn ^{:stratum 0} gate-denial
  "One gate's denial in the :phase/gate-failures shape, one error per message."
  [gate & messages]
  (let [errors (mapv #(hash-map :message %) messages)]
    [{:gate gate :errors errors}]))

(defn ^{:stratum 0} verify-round
  "One :execution/gate-failure-history entry for a denied verify round."
  [gate-failures]
  {:phase :verify :gate-failures gate-failures})

(def ^{:stratum 0} dag-task-input
  "The files and acceptance criteria `dag-sub-workflow/task-sub-input` puts
   on a DAG task's sub-workflow input, from its plan task."
  {:files-in-scope ["docs/architecture/adr-n5.md"]
   :task/acceptance-criteria ["ADR file exists at docs/architecture/adr-n5.md"]})

;------------------------------------------------------------------------------ Test Fixtures
(def ^{:stratum 0} mock-plan-result
  {:plan/id (random-uuid)
   :plan/tasks [{:task "Implement feature X"
                 :file "src/feature.clj"}]})

(def ^{:stratum 0} mock-code-artifact
  {:code/id (random-uuid)
   :code/files [{:path "src/feature.clj"
                 :content "(ns feature)\n(defn new-feature [] :implemented)"
                 :action :create}]
   :code/language "clojure"
   :code/summary "Implemented feature X"})

(def ^{:stratum 0} mock-empty-artifact
  {:code/id (random-uuid)
   :code/files []
   :code/language "clojure"
   :code/summary "No code generated"})

(defn ^{:stratum 0} mock-curator-success
  "Mock for agent/curate-implement-output that returns success.

   The real curator inspects the executor environment for written files;
   tests that don't actually write files need to bypass that inspection."
  [{:keys [implementer-result]}]
  (response/success (:output implementer-result)
                    {:metrics (:metrics implementer-result)}))

(deftest ^{:stratum 0} resolve-worktree-path-result-returns-anomaly-test
  (testing "missing implement worktree is available as anomaly data"
    (let [result (#'impl-context/resolve-worktree-path-result {:execution/id :test})]
      (is (anomaly/anomaly? result))
      (is (= :invalid-input (:anomaly/type result)))
      (is (= :anomalies.phase/enter-failed (:anomaly/subtype result)))
      (is (= [:execution/id] (get-in result [:anomaly/data :ctx-keys]))))))

(defn ^{:stratum 0} mock-curator-error
  "Mock for agent/curate-implement-output that returns the same error
   the implementer produced — used by tests verifying exception/error
   propagation without coupling to the curator's no-files verdict."
  [{:keys [implementer-result]}]
  (let [err (:error implementer-result)]
    (response/error (or (:message err) "Implementation failed")
                    {:data (or (:data err) {})})))

;; Defaults Tests
(deftest ^{:stratum 0} default-config-test
  (testing "implement phase has correct default configuration"
    (is (= :implementer (:agent implement/default-config)))
    (is (= [:syntax :format :lint :no-secrets :codex-consultation :stale-references] (:gates implement/default-config)))
    (is (map? (:budget implement/default-config)))
    (is (= 30000 (get-in implement/default-config [:budget :tokens])))
    (is (= 3 (get-in implement/default-config [:budget :iterations])))
    (is (= 600 (get-in implement/default-config [:budget :time-seconds])))))

(deftest ^{:stratum 0} implement-re-entry-keeps-the-recorded-task-base-test
  (testing "a resumed implement recovers the base its earlier attempt recorded, not the restored HEAD"
    (is (= ["task-base"]
           (#'impl-context/task-base-refs
            {:execution/environment-metadata {:base-sha "restored-head"}
             :execution/phase-results {:implement {:artifact {:code/base-refs ["task-base"]}}}}))))
  (testing "with nothing recorded it computes fresh candidates"
    (is (= ["restored-head"]
           (#'impl-context/task-base-refs {:execution/environment-metadata {:base-sha "restored-head"}})))))

(deftest ^{:stratum 0} capsule-file-reads-use-the-capsule-checkout-test
  (testing "scope files are read from the capsule's checkout, not the host worktree path"
    (let [seen (atom [])
          ctx  {:execution/execute-fn (fn [_executor _env-id _cmd opts]
                                        (swap! seen conj (:workdir opts))
                                        {:data {:stdout "x" :exit-code 0}})
                :execution/executor ::capsule
                :execution/environment-id "env-1"
                :execution/capsule-workdir "/workspace"}]
      (#'impl-context/resolve-existing-files ctx {} "/host/worktrees/task-1" ["src/a.clj"])
      (is (= ["/workspace"] (distinct @seen))))))

(deftest ^{:stratum 0} phase-defaults-registration-test
  (testing "implement phase defaults are registered"
    (let [defaults (phase/phase-defaults :implement)]
      (is (some? defaults))
      (is (= :implementer (:agent defaults)))
      (is (= [:syntax :format :lint :no-secrets :codex-consultation :stale-references] (:gates defaults))))))

(deftest ^{:stratum 0} base-ref-candidates-include-resume-merge-base-ranges-test
  (testing "resumed workspaces diff from the original spec base to restored HEAD"
    (let [candidates (#'impl-context/base-ref-candidates
                      {:execution/environment-metadata {:base-sha "task-sha"
                                                        :base-branch "task-restored"}
                       :execution/opts {:resume-workspace {:branch "task-restored"}}
                       :execution/input {:context {:git-commit "spec-sha"
                                                   :git-branch "dogfood/source"}}})]
      (is (= ["spec-sha...HEAD"
              "refs/remotes/origin/dogfood/source...HEAD"
              "origin/dogfood/source...HEAD"
              "refs/heads/dogfood/source...HEAD"
              "task-sha"
              "refs/remotes/origin/task-restored"
              "origin/task-restored"
              "refs/heads/task-restored"]
             candidates)))))

(deftest ^{:stratum 0} leave-implement-handles-nil-start-time-test
  (testing "leave-implement does not NPE when resume left timing or iteration fields nil"
    (let [interceptor (phase/get-phase-interceptor {:phase :implement})
          ctx {:phase {:result {:status :error
                                :error {:message "agent failed"}}
                       :budget {:iterations 2}
                       :iterations nil}
               :execution/metrics {:tokens 0 :duration-ms 0}}
          result ((:leave interceptor) ctx)]
      (is (some? result) "leave-implement should not throw")
      (is (= 0 (get-in result [:phase :duration-ms]))
          "Duration should default to 0 when start-time is nil")
      (is (= 0 (get-in result [:metrics :implementation :repair-cycles]))
          "Nil iterations should fall back to first-attempt metrics"))))

;; Stream watchdog stall classification
(defn- ^{:stratum 0} mock-curator-no-files
  "Mock curator returning the terminal :curator/no-files-written verdict —
   the empty-diff outcome a killed/stalled agent leaves behind."
  [_]
  (response/error "No files written to environment"
                  {:data {:code :curator/no-files-written}}))

;; Capsule File Loading
(deftest ^{:stratum 0} load-files-from-capsule-reads-via-execute-fn-test
  (testing "load-files-from-capsule reads files via execute-fn"
    (let [execute-fn (fn [_executor _env-id cmd _opts]
                       (cond
                         (= cmd "cat '/workspace/src/core.clj'")
                         {:data {:stdout "(ns core)" :exit-code 0}}

                         (= cmd "cat '/workspace/src/util.clj'")
                         {:data {:stdout "(ns util)" :exit-code 0}}

                         :else
                         {:data {:stdout "" :exit-code 1}}))
          result (#'impl-context/load-files-from-capsule
                  execute-fn :mock-executor :mock-env-id "/workspace"
                  ["src/core.clj" "src/util.clj"])]
      (is (= 2 (count result)))
      (is (= "src/core.clj" (:path (first result))))
      (is (= "(ns core)" (:content (first result))))
      (is (= "(ns util)" (:content (second result)))))))

(deftest ^{:stratum 0} load-files-from-capsule-skips-missing-files-test
  (testing "load-files-from-capsule skips files that don't exist in capsule"
    (let [execute-fn (fn [_executor _env-id cmd _opts]
                       (if (= cmd "cat '/workspace/src/exists.clj'")
                         {:data {:stdout "(ns exists)" :exit-code 0}}
                         {:data {:stdout "" :exit-code 1}}))
          result (#'impl-context/load-files-from-capsule
                  execute-fn :mock-executor :mock-env-id "/workspace"
                  ["src/exists.clj" "src/missing.clj"])]
      (is (= 1 (count result)))
      (is (= "src/exists.clj" (:path (first result)))))))

(deftest ^{:stratum 0} load-files-from-capsule-returns-nil-for-empty-scope-test
  (testing "load-files-from-capsule returns nil when no files in scope"
    (is (nil? (#'impl-context/load-files-from-capsule
               (fn [& _] nil) :x :y "/w" [])))))

(deftest ^{:stratum 0} load-files-from-capsule-shell-metacharacters-test
  (testing "load-files-from-capsule shell-quotes paths with spaces, $, and embedded single quotes"
    (let [captured-cmds (atom [])
          execute-fn (fn [_executor _env-id cmd _opts]
                       (swap! captured-cmds conj cmd)
                       {:data {:stdout "content" :exit-code 0}})
          _ (#'impl-context/load-files-from-capsule
             execute-fn :mock-executor :mock-env-id "/w"
             ["src/my file.clj" "src/$var.clj" "src/it's.clj"])]
      (is (= "cat '/w/src/my file.clj'" (nth @captured-cmds 0)))
      (is (= "cat '/w/src/$var.clj'" (nth @captured-cmds 1)))
      (is (= "cat '/w/src/it'\"'\"'s.clj'" (nth @captured-cmds 2))))))

(deftest ^{:stratum 0} resolve-existing-files-uses-capsule-in-governed-mode-test
  (testing "resolve-existing-files prefers capsule path when execute-fn is on context"
    (let [capsule-called (atom false)
          execute-fn (fn [_executor _env-id _cmd _opts]
                       (reset! capsule-called true)
                       {:data {:stdout "(ns capsule)" :exit-code 0}})
          ctx {:execution/execute-fn execute-fn
               :execution/executor :mock
               :execution/environment-id :mock-env}
          result (#'impl-context/resolve-existing-files
                  ctx nil "/workspace" ["src/a.clj"])]
      (is @capsule-called "Should have called execute-fn")
      (is (= 1 (count result))))))

;------------------------------------------------------------------------------ Rate-limit classifier (2026-04-17 widening)
;; Tests for `implement-result/rate-limit-in-result?`.
(defn- ^{:stratum 0} rate-limit? [result]
  (implement-result/rate-limit-in-result? result))

;------------------------------------------------------------------------------ Network-drop classifier (PR-C of network-resilience stack)
;; Tests for `implement-result/network-drop-in-result?`. PR-B's
;; network-monitor emits the verdict in three locations the classifier
;; matches against: the canonical agent result shape produced by
;; `result-boundary/error-response` (`[:error :data :timeout :type]`),
;; the raw exec-result shape (`[:timeout :type]`) for test harnesses,
;; and the formatted-error-message channel.
(defn- ^{:stratum 0} network-drop? [result]
  (implement-result/network-drop-in-result? result))

;------------------------------------------------------------------------------ Backend-timeout classifier (PR-C of phase-timeout stack)
;; Companion to the network-drop classifier — same three-location path
;; priority but matches the implementer's `:stream-idle` / `:hard-limit`
;; adaptive-timeout types. The two arms are mutually
;; exclusive on `:timeout :type` so they never both fire on the same
;; result.
(defn- ^{:stratum 0} backend-timeout? [result]
  (implement-result/backend-timeout-in-result? result))

(deftest ^{:stratum 0} preserve-consultation-no-consultation-unchanged-test
  (testing "no consultation on the full result -> lightweight result
            untouched (no empty :output key invented)"
    (let [lightweight {:status :success :environment-id :env}]
      (is (identical? lightweight
                      (implement-result/preserve-consultation
                       lightweight {:output {:code/summary "done"}}))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} create-base-context
  "Create minimal execution context for testing."
  []
  {:execution/id (random-uuid)
   :execution/environment-id (random-uuid)
   :execution/worktree-path "/tmp/test-worktree"
   :execution/input {:description "Test implementation"
                     :title "Add feature"
                     :intent "testing"}
   :execution/metrics {:tokens 0 :duration-ms 0}
   :execution/phase-results {:plan {:result {:status :success
                                            :output mock-plan-result}}}})

(deftest ^{:stratum 1} retry-instruction-names-no-submit-tool-test
  (testing "given a retry → the instruction asks for files, not a submit call"
    (is (nil? (re-find submit-mention
                       (messages/t :implement/retry-instruction))))))

(deftest ^{:stratum 1} rate-limit-classifier-detects-classic-keywords-test
  (testing "classic patterns from the narrow regex still match"
    (doseq [msg ["You've hit your limit"
                 "Rate-limit exceeded"
                 "Got HTTP 429 from backend"
                 "Quota exceeded"
                 "Your quota resets 2pm EST"]]
      (is (rate-limit? {:error {:message msg}})
          (str "should classify as rate-limit: " msg)))))

(deftest ^{:stratum 1} rate-limit-classifier-detects-widened-patterns-test
  (testing "patterns added 2026-04-17 after dogfood observation"
    (doseq [msg ["HTTP 503 Service Unavailable"
                 "Too Many Requests"
                 "Model is overloaded, please try again later"
                 "Backend at capacity"
                 "Request was throttled"
                 "You\u2019ve hit your usage limit"       ; curly apostrophe
                 "You've hit your weekly limit · resets Dec 13, 3pm (UTC)"
                 "Please try again in 30 seconds"]]
      (is (rate-limit? {:error {:message msg}})
          (str "should classify as rate-limit: " msg)))))

(deftest ^{:stratum 1} rate-limit-classifier-ignores-unrelated-errors-test
  (testing "ordinary task errors do NOT match rate-limit patterns"
    (doseq [msg ["Syntax error at line 5"
                 "File not found: src/foo.clj"
                 "Test failed: expected 1 got 2"
                 nil]]
      (is (not (rate-limit? {:error {:message msg}}))
          (str "should NOT classify as rate-limit: " (pr-str msg))))))

(deftest ^{:stratum 1} rate-limit-classifier-flags-suspicious-short-termination-test
  (testing "curator no-files + <30s duration = infra failure (observed 2026-04-17)"
    ;; The motivating case: LLM backend returned empty content in ~4s; the
    ;; curator fast-failed with :curator/no-files-written. Classifier should
    ;; now route this through rate-limit handling (pause/resume), not terminate.
    (is (rate-limit?
         {:status :error
          :error {:message "Curator: implementer wrote no files to the environment"
                  :data {:code :curator/no-files-written}}
          :metrics {:duration-ms 4567}}))))

(deftest ^{:stratum 1} network-drop-classifier-matches-canonical-agent-result-shape-test
  ;; Production path: `streaming-error-response` builds an llm-error
  ;; map with `:timeout` on the `:error`; `result-boundary/error-
  ;; response` merges that into `[:error :data]` via `response/error`.
  ;; This is the shape the implement phase actually sees from a real
  ;; network-drop, so it's the primary classifier target.
  (testing "[:error :data :timeout :type] = :network-drop → true"
    (is (network-drop?
          {:status :error
           :error {:message "Adaptive timeout: Network drop: 3 consecutive probes failed for claude (type: network-drop, elapsed: 30000ms)"
                   :data {:type "adaptive_timeout"
                          :stderr ""
                          :stdout ""
                          :timeout {:type :network-drop
                                    :backend-key :claude
                                    :elapsed-ms 30000
                                    :message "Network drop: 3 consecutive probes failed for claude"}}}}))))

(deftest ^{:stratum 1} network-drop-classifier-matches-raw-timeout-shape-test
  ;; Back-compat for raw stream-exec-fn results that haven't been
  ;; wrapped by result-boundary/error-response yet (test harnesses,
  ;; direct exec-result captures). Production rarely takes this path.
  (testing "raw top-level [:timeout :type] = :network-drop → true"
    (is (network-drop? {:timeout {:type :network-drop
                                  :backend-key :claude
                                  :elapsed-ms 30000
                                  :message "Network drop: 3 consecutive probes failed for claude"}}))))

(deftest ^{:stratum 1} network-drop-classifier-matches-formatted-error-message-test
  (testing "[:error :message] carrying the formatted Adaptive timeout text → true"
    ;; format-timeout-error produces:
    ;;   "Adaptive timeout: <message> (type: <type-keyword>, elapsed: <n>ms)"
    (is (network-drop?
          {:error {:message "Adaptive timeout: Network drop: 3 consecutive probes failed for claude (type: network-drop, elapsed: 30000ms)"}})))

  (testing "case-insensitive match on the explicit `type:` marker"
    ;; Anchored on the documented format-timeout-error fragment so a
    ;; conversational message that happens to mention 'network drop'
    ;; in prose does NOT trip the classifier.
    (is (network-drop? {:error {:message "TYPE: NETWORK-DROP at provider"}}))
    (is (network-drop?
          {:error {:message "...adaptive timeout (type:network-drop, elapsed:...)"}}))))

(deftest ^{:stratum 1} network-drop-classifier-ignores-unrelated-results-test
  (testing "successful or non-network errors must NOT classify as network-drop"
    (is (not (network-drop? {:status :success :output "ok"})))
    (is (not (network-drop? {:status :error :error {:message "Rate limit exceeded"}})))
    (is (not (network-drop? {:status :error :error {:message "Syntax error at line 5"}})))
    (is (not (network-drop? {:timeout {:type :hard-limit :elapsed-ms 600000}}))
        "hard-limit timeout is a distinct envelope — different recovery strategy")
    (is (not (network-drop? {:timeout {:type :stream-idle :elapsed-ms 120000}})))
    (is (not (network-drop?
               {:error {:data {:timeout {:type :hard-limit :elapsed-ms 600000}}}}))
        "nested hard-limit envelope is also distinct"))

  (testing "prose mentions of 'network drop' without the type marker do NOT match"
    ;; Regression for tightened regex — only the explicit
    ;; `type: network-drop` marker emitted by format-timeout-error
    ;; should trip the classifier, not the bare phrase.
    (is (not (network-drop?
               {:error {:message "Network Drop detected on upstream connection"}})))
    (is (not (network-drop?
               {:error {:message "Network drop: please retry shortly"}}))))

  (testing "empty / missing structures classify cleanly as false"
    (is (not (network-drop? {:error {:message nil}})))
    (is (not (network-drop? {})))))

(deftest ^{:stratum 1} network-drop-classifier-distinct-from-rate-limit-test
  ;; Both classifiers exist because the two anomalies want different
  ;; recovery strategies: rate-limit pauses + waits; network-drop
  ;; retries from the last persisted checkpoint. Confirm a real
  ;; network-drop result does NOT also classify as rate-limit (and vice
  ;; versa) — otherwise the two branches would race in the leave-
  ;; implement cond. Uses the canonical [:error :data :timeout] shape
  ;; the implement phase actually receives, not the raw top-level form.
  (let [network-result {:status :error
                        :error {:message "Adaptive timeout: Network drop: 3 consecutive probes failed for claude (type: network-drop, elapsed: 30000ms)"
                                :data {:type "adaptive_timeout"
                                       :timeout {:type :network-drop
                                                 :backend-key :claude
                                                 :elapsed-ms 30000}}}}
        rate-limit-result {:error {:message "HTTP 429 rate limit exceeded"}}]
    (is (network-drop? network-result))
    (is (not (rate-limit? network-result))
        "network-drop must NOT trip the rate-limit classifier")
    (is (rate-limit? rate-limit-result))
    (is (not (network-drop? rate-limit-result))
        "rate-limit must NOT trip the network-drop classifier")))

(deftest ^{:stratum 1} backend-timeout-classifier-matches-stream-idle-canonical-shape-test
  ;; The 2026-06-05 dogfood (`adhoc-944448986`) revealed this exact
  ;; production shape on the reviewer side; PR-C wires the implement-
  ;; phase equivalent.
  (testing "[:error :data :timeout :type] = :stream-idle → true"
    (is (backend-timeout?
          {:status :error
           :error {:message "Adaptive timeout: No stream output for 360000ms (type: stream-idle, elapsed: 360087ms)"
                   :data {:type "adaptive_timeout"
                          :timeout {:type :stream-idle
                                    :elapsed-ms 360087}}}}))))

(deftest ^{:stratum 1} backend-timeout-classifier-matches-hard-limit-canonical-shape-test
  (testing "[:error :data :timeout :type] = :hard-limit → true"
    (is (backend-timeout?
          {:status :error
           :error {:data {:timeout {:type :hard-limit
                                    :elapsed-ms 600000}}}}))))

(deftest ^{:stratum 1} backend-timeout-classifier-matches-raw-timeout-shape-test
  (testing "raw top-level [:timeout :type] for back-compat / test harnesses"
    (is (backend-timeout? {:timeout {:type :stream-idle :elapsed-ms 360000}}))
    (is (backend-timeout? {:timeout {:type :hard-limit  :elapsed-ms 600000}}))))

(deftest ^{:stratum 1} backend-timeout-classifier-matches-formatted-error-message-test
  (testing "[:error :message] carrying the explicit `type:` marker"
    (is (backend-timeout?
          {:error {:message "Adaptive timeout: No stream output for 360000ms (type: stream-idle, elapsed: 360087ms)"}}))
    (is (backend-timeout?
          {:error {:message "Adaptive timeout: hard-limit hit (type: hard-limit, elapsed: 600000ms)"}})))

  (testing "case-insensitive match on the type marker"
    (is (backend-timeout? {:error {:message "TYPE: STREAM-IDLE at provider"}}))
    (is (backend-timeout? {:error {:message "...type:Hard-Limit..."}}))))

(deftest ^{:stratum 1} backend-timeout-classifier-ignores-unrelated-results-test
  (testing "successful or non-timeout errors must NOT classify"
    (is (not (backend-timeout? {:status :success :output "ok"})))
    (is (not (backend-timeout? {:status :error :error {:message "Rate limit exceeded"}})))
    (is (not (backend-timeout? {:status :error :error {:message "Syntax error at line 5"}})))
    (is (not (backend-timeout? {})))
    (is (not (backend-timeout? {:error {:message nil}}))))

  (testing "network-drop is a DISTINCT envelope — must NOT classify as backend-timeout"
    ;; The two arms are mutually exclusive on `:timeout :type`; this
    ;; is the contract `leave-implement` relies on so the cond chain
    ;; can't accidentally route a network-drop through the backend-
    ;; timeout branch (or vice versa).
    (is (not (backend-timeout? {:timeout {:type :network-drop :elapsed-ms 30000}})))
    (is (not (backend-timeout?
               {:error {:data {:timeout {:type :network-drop :elapsed-ms 30000}}}})))
    (is (not (backend-timeout?
               {:error {:message "Adaptive timeout: (type: network-drop, elapsed: 30000ms)"}}))))

  (testing "prose mentions without the type marker do NOT match"
    (is (not (backend-timeout? {:error {:message "Stream idle on UI subscription"}})))
    (is (not (backend-timeout? {:error {:message "Provider hard-limit across regions"}})))))

(deftest ^{:stratum 1} backend-timeout-classifier-distinct-from-network-drop-and-rate-limit-test
  ;; Three classifiers feed three distinct verdicts:
  ;; - backend-timeout      → :implement/backend-timeout (retriable + terminal)
  ;; - network-drop         → :implement/network-dropped (retriable + terminal)
  ;; - rate-limit           → :implement/rate-limited    (immediate terminal)
  ;; The leave-implement cond chain depends on no two firing on the
  ;; same result.
  (let [stream-idle-result {:status :error
                            :error {:data {:timeout {:type :stream-idle :elapsed-ms 360000}}}}
        network-drop-result {:status :error
                             :error {:data {:timeout {:type :network-drop :elapsed-ms 30000}}}}
        rate-limit-result {:error {:message "HTTP 429 rate limit exceeded"}}]
    (testing "stream-idle classifies as backend-timeout only"
      (is (backend-timeout? stream-idle-result))
      (is (not (network-drop? stream-idle-result)))
      (is (not (rate-limit? stream-idle-result))))
    (testing "network-drop classifies as network-drop only"
      (is (network-drop? network-drop-result))
      (is (not (backend-timeout? network-drop-result)))
      (is (not (rate-limit? network-drop-result))))
    (testing "rate-limit classifies as rate-limit only"
      (is (rate-limit? rate-limit-result))
      (is (not (backend-timeout? rate-limit-result)))
      (is (not (network-drop? rate-limit-result))))))

(deftest ^{:stratum 1} rate-limit-classifier-does-not-flag-legitimate-curator-failures-test
  (testing "curator no-files after a full-length attempt is a real task failure"
    ;; If the implementer ran for the full ~11 min and still wrote nothing,
    ;; that's a real task problem (prompt, scope, tooling) — not an infra hiccup.
    ;; Should NOT be classified as rate-limit; should fall through to terminal.
    (is (not (rate-limit?
              {:status :error
               :error {:message "Curator: implementer wrote no files to the environment"
                       :data {:code :curator/no-files-written}}
               :metrics {:duration-ms 660000}})))))  ; 11 min

(deftest ^{:stratum 1} rate-limit-classifier-does-not-flag-short-but-successful-test
  (testing "fast completion WITHOUT the curator no-files signal is not infra-suspect"
    (is (not (rate-limit? {:status :success
                           :metrics {:duration-ms 1000}})))))

(deftest ^{:stratum 1} rate-limit-classifier-zero-duration-does-not-flag-test
  (testing "missing/zero duration does not satisfy the short-termination heuristic"
    (is (not (rate-limit?
              {:status :error
               :error {:message "x" :data {:code :curator/no-files-written}}
               :metrics {:duration-ms 0}})))))

(deftest ^{:stratum 1} test-a-dag-task-s-files-are-the-files-loaded
  (let [files (:files-in-scope dag-task-input)
        scope ["docs/architecture/"]]
    (testing "given a DAG task's input → its files"
      (is (= files (impl-context/resolve-files-in-scope dag-task-input))))
    (testing "given a spec run's reference files under :context as well →
              those, as before"
      (is (= ["README.md"] (impl-context/resolve-files-in-scope
                            (assoc dag-task-input :context {:files-in-scope ["README.md"]})))))
    (testing "given the task's files and an intent scope → the task's files"
      (is (= files (impl-context/resolve-files-in-scope
                    (assoc dag-task-input :intent {:scope scope})))))
    (testing "given no task files, empty ones or a hand-written plan's scalar,
              with an intent scope → the intent scope"
      (doseq [task-files [nil [] :all "src/a.clj"]]
        (is (= scope (impl-context/resolve-files-in-scope
                      {:files-in-scope task-files :intent {:scope scope}}))
            (pr-str task-files))))))

;------------------------------------------------------------------------------ Layer 2

;; Interceptor Enter Tests
(deftest ^{:stratum 2} enter-implement-sets-phase-metadata-test
  (testing "implement phase sets correct phase metadata"
    (with-redefs [agent/create-implementer (fn [_] {:type :mock-implementer})
                  agent/invoke (fn [_ _ _]
                                (response/success nil {:tokens 1000 :duration-ms 2000}))]
      (let [ctx (create-base-context)
            ctx-with-config (assoc ctx :phase-config {:phase :implement})
            interceptor (phase/get-phase-interceptor {:phase :implement})
            result ((:enter interceptor) ctx-with-config)]

        (is (= :implement (get-in result [:phase :name])))
        (is (= :implementer (get-in result [:phase :agent])))
        (is (= :running (get-in result [:phase :status])))))))

(deftest ^{:stratum 2} leave-implement-result-contains-environment-id-test
  (testing "leave-implement stores environment-id in result, not serialized :code/files"
    (with-redefs [agent/create-implementer (fn [_] {:type :mock-implementer})
                  agent/invoke (fn [_ _ _]
                                (response/success nil {:tokens 800 :duration-ms 1500}))
                  agent/curate-implement-output mock-curator-success]
      (let [env-id (random-uuid)
            ctx (-> (create-base-context)
                    (assoc :execution/environment-id env-id))
            ctx-with-config (assoc ctx :phase-config {:phase :implement})
            interceptor (phase/get-phase-interceptor {:phase :implement})
            enter-result ((:enter interceptor) ctx-with-config)
            final-result ((:leave interceptor) enter-result)]

        (is (= :completed (get-in final-result [:phase :status]))
            "Phase should complete when agent returns success with nil output")
        (is (= env-id (get-in final-result [:phase :result :environment-id]))
            "Result should reference the environment-id")
        (is (= [:codex/consultation]
               (keys (get-in final-result [:phase :result :output])))
            "Result should NOT contain serialized :output / :code/files —
             only consultation provenance survives (attached on every
             result since the consultation-on-failure fix)")))))

(deftest ^{:stratum 2} leave-implement-preserves-codex-consultation-test
  (testing "the lightweight success result keeps :codex/consultation — the
            gap instrument reads delivery provenance from the durable
            record, and the wholesale result replacement was destroying it
            (every successful DAG-task implement looked undelivered)"
    (with-redefs [agent/create-implementer (fn [_] {:type :mock-implementer})
                  agent/invoke (fn [_ _ _]
                                (response/success nil {:tokens 800 :duration-ms 1500}))
                  agent/curate-implement-output mock-curator-success]
      (let [consultation {:pinned? true :status :delivered
                          :situation "changing-one-side-of-a-boundary"}
            ctx (-> (create-base-context)
                    (assoc :execution/environment-id (random-uuid))
                    (assoc :phase-config {:phase :implement}))
            interceptor (phase/get-phase-interceptor {:phase :implement})
            enter-result (-> ((:enter interceptor) ctx)
                             (assoc-in [:phase :result :output :codex/consultation]
                                       consultation)
                             (assoc-in [:phase :result :output :code/summary] "done"))
            final-result ((:leave interceptor) enter-result)]
        (is (= :completed (get-in final-result [:phase :status])))
        (is (= consultation
               (get-in final-result [:phase :result :output :codex/consultation]))
            "consultation provenance survives the lightweight replacement")
        (is (nil? (get-in final-result [:phase :result :output :code/summary]))
            "everything else in :output is still dropped")))))

(deftest ^{:stratum 2} leave-implement-tolerates-nil-tokens-metrics-test
  (testing "an agent result with an EXPLICIT nil :tokens (file-artifact fallback
            path) does not NPE in leave — tokens coerce to 0, verdict survives"
    (with-redefs [agent/create-implementer (fn [_] {:type :mock-implementer})
                  agent/invoke (fn [_ _ _]
                                (response/success nil {:tokens nil :duration-ms 1200}))
                  agent/curate-implement-output mock-curator-success]
      (let [ctx (-> (create-base-context)
                    (assoc :execution/environment-id (random-uuid)))
            ctx-with-config (assoc ctx :phase-config {:phase :implement})
            interceptor (phase/get-phase-interceptor {:phase :implement})
            enter-result ((:enter interceptor) ctx-with-config)
            ;; Pre-fix this threw a message-less NullPointerException.
            final-result ((:leave interceptor) enter-result)]
        (is (= :completed (get-in final-result [:phase :status])))
        (is (number? (get-in final-result [:execution/metrics :tokens]))
            "nil agent tokens accumulate as 0, not a throw")
        (is (not (contains? (get-in final-result [:phase :metrics]) :cost-usd))
            "no agent cost: the phase reports none rather than a guess")))))

(deftest ^{:stratum 2} leave-implement-drops-a-nil-agent-cost-test
  (testing "an agent result whose metrics carry :cost-usd nil (the
            implementer's already-implemented response on an unpriced model)
            leaves no :cost-usd in the phase metrics: schema/Metrics allows
            the key only as a number"
    (with-redefs [agent/create-implementer (fn [_] {:type :mock-implementer})
                  agent/invoke (fn [_ _ _]
                                (response/success nil {:tokens 10 :duration-ms 100}))
                  agent/curate-implement-output mock-curator-success]
      (let [ctx (assoc (create-base-context) :execution/environment-id (random-uuid))
            interceptor (phase/get-phase-interceptor {:phase :implement})
            enter-result ((:enter interceptor) (assoc ctx :phase-config {:phase :implement}))
            nil-cost (assoc-in enter-result [:phase :result :metrics]
                               {:tokens 10 :duration-ms 100 :cost-usd nil})
            final-result ((:leave interceptor) nil-cost)]
        (is (not (contains? (get-in final-result [:phase :metrics]) :cost-usd)))
        (is (= 10 (get-in final-result [:phase :metrics :tokens])))))))

(deftest ^{:stratum 2} leave-implement-boundary-coerces-raw-invalid-metrics-test
  (testing "metrics that bypass the response builders (raw nil :tokens) are
            caught at the phase-input boundary and coerced, not NPE'd"
    (with-redefs [agent/create-implementer (fn [_] {:type :mock-implementer})
                  agent/invoke (fn [_ _ _]
                                (response/success nil {:tokens 10 :duration-ms 100}))
                  agent/curate-implement-output mock-curator-success]
      (let [ctx (-> (create-base-context)
                    (assoc :execution/environment-id (random-uuid)))
            ctx-with-config (assoc ctx :phase-config {:phase :implement})
            interceptor (phase/get-phase-interceptor {:phase :implement})
            enter-result ((:enter interceptor) ctx-with-config)
            ;; Inject a raw, schema-invalid metrics map AFTER enter — simulates
            ;; a producer that did not go through response/success.
            tampered (assoc-in enter-result [:phase :result :metrics] {:tokens nil})
            final-result ((:leave interceptor) tampered)]
        (is (number? (get-in final-result [:execution/metrics :tokens]))
            "boundary coerced the invalid metrics; no NPE")
        (is (number? (get-in final-result [:execution/metrics :cost-usd]))))))
  (testing "a non-map :metrics (wrong shape entirely) is coerced, not thrown"
    (with-redefs [agent/create-implementer (fn [_] {:type :mock-implementer})
                  agent/invoke (fn [_ _ _]
                                (response/success nil {:tokens 10 :duration-ms 100}))
                  agent/curate-implement-output mock-curator-success]
      (let [ctx (assoc (create-base-context) :execution/environment-id (random-uuid))
            interceptor (phase/get-phase-interceptor {:phase :implement})
            enter-result ((:enter interceptor) (assoc ctx :phase-config {:phase :implement}))
            tampered (assoc-in enter-result [:phase :result :metrics] "not-a-map")
            final-result ((:leave interceptor) tampered)]
        (is (number? (get-in final-result [:execution/metrics :tokens]))
            "non-map metrics coerced to a valid shape; no throw")))))

(deftest ^{:stratum 2} implement-reads-plan-from-context-test
  (testing "implement phase reads plan from execution phase results"
    (let [plan-read-atom (atom nil)]
      (with-redefs [agent/create-implementer (fn [_] {:type :mock-implementer})
                    agent/invoke (fn [_agent task _ctx]
                                  ;; Capture what plan was passed to agent
                                  (reset! plan-read-atom (:task/plan task))
                                  (response/success mock-code-artifact
                                                  {:tokens 500 :duration-ms 1000}))]
        (let [ctx (create-base-context)
              ctx-with-config (assoc ctx :phase-config {:phase :implement})
              interceptor (phase/get-phase-interceptor {:phase :implement})
              _result ((:enter interceptor) ctx-with-config)]
          
          ;; Verify plan was read from context and passed to agent
          (is (some? @plan-read-atom)
              "Agent should receive plan from context")
          (is (= (:plan/id mock-plan-result) (:plan/id @plan-read-atom))
              "Agent should receive the correct plan"))))))

(deftest ^{:stratum 2} implement-handles-nil-output-test
  (testing "implement phase treats nil agent output as success — code is in the environment"
    (with-redefs [agent/create-implementer (fn [_] {:type :mock-implementer})
                  agent/invoke (fn [_ _ _]
                                (response/success nil {:tokens 200 :duration-ms 500}))
                  agent/curate-implement-output mock-curator-success]
      (let [ctx (create-base-context)
            ctx-with-config (assoc ctx :phase-config {:phase :implement})
            interceptor (phase/get-phase-interceptor {:phase :implement})
            enter-result ((:enter interceptor) ctx-with-config)
            final-result ((:leave interceptor) enter-result)]

        (is (= :completed (get-in final-result [:phase :status]))
            "Phase should complete — nil output means code is in environment, not an error")
        (is (= :success (get-in final-result [:phase :result :status]))
            "Result status should be :success")))))

(deftest ^{:stratum 2} implement-marks-curator-recovered-errors-as-degraded-handoff-test
  (testing "curator recovery after an implementer-side error is marked as a degraded handoff"
    (with-redefs [agent/create-implementer (fn [_] {:type :mock-implementer})
                  agent/invoke (fn [_ _ _]
                                 (response/error "LLM output parse failed"
                                                 {:tokens 50 :duration-ms 250}))
                  agent/curate-implement-output
                  (fn [_]
                    (response/success {:code/files [{:path "src/core.clj"
                                                     :content "(ns core)"
                                                     :action :create}]
                                       :code/summary "curated recovery"}
                                      {:metrics {:tokens 25 :duration-ms 50}}))]
      (let [ctx (create-base-context)
            ctx-with-config (assoc ctx :phase-config {:phase :implement})
            interceptor (phase/get-phase-interceptor {:phase :implement})
            enter-result ((:enter interceptor) ctx-with-config)
            final-result ((:leave interceptor) enter-result)]
        (is (= :completed (get-in final-result [:phase :status])))
        (is (true? (get-in enter-result [:phase :result :degraded-handoff?]))
            "Recovered curator output must mark the handoff as degraded")
        (is (true? (get-in enter-result [:phase :result :success?]))
            "Recovered curator output must normalize the result to success for downstream phase accounting")
        (is (true? (get-in final-result [:phase :artifact :code/degraded-handoff?])))
        (is (= :error (get-in final-result [:phase :artifact :code/raw-agent-status])))))))

(deftest ^{:stratum 2} implement-marks-curator-recovered-failure-shape-as-degraded-handoff-test
  (testing "curator recovery from a thrown-exception (response/failure :success false) handoff is still marked degraded"
    ;; response/error? must catch :success false (the shape produced when
    ;; agent/invoke throws and the wrapper synthesizes a failure response)
    ;; in addition to :status :error / :failed. A naive (= :error :status)
    ;; check would silently leave this handoff untagged.
    (with-redefs [agent/create-implementer (fn [_] {:type :mock-implementer})
                  agent/invoke (fn [_ _ _]
                                 (response/failure "Implementation failed"
                                                   {:tokens 50 :duration-ms 250}))
                  agent/curate-implement-output
                  (fn [_]
                    (response/success {:code/files [{:path "src/core.clj"
                                                     :content "(ns core)"
                                                     :action :create}]
                                       :code/summary "curated recovery"}
                                      {:metrics {:tokens 25 :duration-ms 50}}))]
      (let [ctx (create-base-context)
            ctx-with-config (assoc ctx :phase-config {:phase :implement})
            interceptor (phase/get-phase-interceptor {:phase :implement})
            enter-result ((:enter interceptor) ctx-with-config)]
        (is (true? (get-in enter-result [:phase :result :degraded-handoff?]))
            ":success false must still trigger the degraded-handoff flag")))))

(deftest ^{:stratum 2} implement-does-not-mark-metadata-only-mcp-submit-as-degraded-test
  (testing "curator recovery after a metadata-only MCP submit is a normal Codex handoff"
    (with-redefs [agent/create-implementer (fn [_] {:type :mock-implementer})
                  agent/invoke (fn [_ _ _]
                                 (response/error
                                  "LLM response could not be parsed as code artifact"
                                  {:data {:reject/reason :narrative-only-response
                                          :artifact-source :mcp}}))
                  agent/curate-implement-output
                  (fn [_]
                    (response/success {:code/files [{:path "src/core.clj"
                                                     :content "(ns core)"
                                                     :action :create}]
                                       :code/summary "curated recovery"}
                                      {:metrics {:tokens 25 :duration-ms 50}}))]
      (let [ctx (create-base-context)
            ctx-with-config (assoc ctx :phase-config {:phase :implement})
            interceptor (phase/get-phase-interceptor {:phase :implement})
            enter-result ((:enter interceptor) ctx-with-config)
            final-result ((:leave interceptor) enter-result)]
        (is (= :completed (get-in final-result [:phase :status])))
        (is (not (get-in enter-result [:phase :result :degraded-handoff?]))
            "metadata-only MCP submit should not poison deterministic curator recovery")))))

(deftest ^{:stratum 2} implement-does-not-mark-already-implemented-as-degraded-handoff-test
  (testing "curator recovery alongside an :already-implemented agent verdict must NOT flag degraded-handoff"
    ;; :already-implemented is a deliberate skip — the agent correctly
    ;; recognised the work was completed in a prior turn. The curator's
    ;; per-session diff is structurally empty in that case, so any artifact
    ;; the curator surfaces is the prior turn's output, not a recovered
    ;; failure. Tagging it degraded would auto-reject every legitimate
    ;; repair iteration that recognized "already done."
    (with-redefs [agent/create-implementer (fn [_] {:type :mock-implementer})
                  agent/invoke (fn [_ _ _]
                                 {:status  :already-implemented
                                  :output  {:code/id (random-uuid)
                                            :code/files []
                                            :code/summary "prior turn satisfied the task"}
                                  :summary "prior turn satisfied the task"
                                  :metrics {:tokens 0 :duration-ms 0}})
                  agent/curate-implement-output
                  (fn [_]
                    (response/success {:code/files [{:path "src/core.clj"
                                                     :content "(ns core)"
                                                     :action :create}]
                                       :code/summary "curated recovery"}
                                      {:metrics {:tokens 0 :duration-ms 0}}))]
      (let [ctx (create-base-context)
            ctx-with-config (assoc ctx :phase-config {:phase :implement})
            interceptor (phase/get-phase-interceptor {:phase :implement})
            enter-result ((:enter interceptor) ctx-with-config)]
        (is (not (get-in enter-result [:phase :result :degraded-handoff?]))
            ":already-implemented must not set :degraded-handoff?")
        (is (nil? (get-in enter-result [:phase :result :raw-agent-status]))
            "no degraded-handoff means no :raw-agent-status sidecar")))))

(deftest ^{:stratum 2} implement-retries-a-cut-turn-without-curating-it-test
  ;; A turn cut at --max-turns or at the :max-total ceiling leaves its
  ;; partial work on disk. The curator would promote those files as a
  ;; degraded handoff, or, with none on disk, end the phase on its terminal
  ;; no-files verdict. The phase skips it and retries the turn instead.
  (doseq [cut-by [:max-turns :max-total]
          [on-disk curate] {"partial files"
                            (fn [_]
                              (response/success {:code/files [{:path "src/core.clj"
                                                               :content "(ns core"
                                                               :action :create}]}
                                                {:metrics {:tokens 25 :duration-ms 50}}))
                            "no files" mock-curator-no-files}]
    (testing (str cut-by " cut with " on-disk " on disk")
      (let [curated (atom false)]
        (with-redefs [agent/create-implementer (fn [_] {:type :mock-implementer})
                      agent/invoke (fn [_ _ _]
                                     (response/error "Implement turn cut before it finished"
                                                     {:data {:implementer/cut-by cut-by
                                                             :partial-files ["src/core.clj"]}}))
                      agent/curate-implement-output (fn [m] (reset! curated true) (curate m))]
          (let [interceptor (phase/get-phase-interceptor {:phase :implement})
                enter-result ((:enter interceptor)
                              (assoc (create-base-context) :phase-config {:phase :implement}))
                final-result ((:leave interceptor) enter-result)]
            (is (false? @curated) "the cut turn's files are not curated")
            (is (= cut-by (get-in enter-result [:phase :result :error :data :implementer/cut-by])))
            (is (not (get-in enter-result [:phase :result :degraded-handoff?])))
            (is (= :retrying (get-in final-result [:phase :status]))
                "the phase retries the turn within its iteration budget")
            (is (nil? (get-in final-result [:phase :verdict])))))))))

(deftest ^{:stratum 2} implement-does-not-curate-a-stopped-session-test
  ;; A session the context's session check stopped leaves its files on
  ;; disk. The curator would run git on them and promote them as a
  ;; degraded handoff; the implementer's error stands instead.
  (testing "a stopped session with files on disk: no curator, no handoff, the error stands"
    (let [curated (atom false)]
      (with-redefs [agent/create-implementer (fn [_] {:type :mock-implementer})
                    agent/invoke (fn [_ _ _]
                                   (response/error "Session stopped"
                                                   {:data {:implementer/stopped-by :session-check
                                                           :session-check {:changed ["core.fsmonitor"]}}}))
                    agent/curate-implement-output
                    (fn [_]
                      (reset! curated true)
                      (response/success {:code/files [{:path "src/core.clj" :content "(ns core)" :action :create}]}
                                        {:metrics {:tokens 25 :duration-ms 50}}))]
        (let [interceptor (phase/get-phase-interceptor {:phase :implement})
              enter-result ((:enter interceptor)
                            (assoc (create-base-context) :phase-config {:phase :implement}))]
          (is (false? @curated))
          (is (= "Session stopped" (get-in enter-result [:phase :result :error :message])))
          (is (not (get-in enter-result [:phase :result :degraded-handoff?])))
          (is (nil? (get-in enter-result [:phase :result :output :code/files]))))))))

(deftest ^{:stratum 2} implement-retries-a-thrown-turn-without-curating-it-test
  ;; An implementer that throws (a stream read failure, an interrupt) is
  ;; turned into an error by the agent boundary. Its session may have
  ;; written nothing, while the task's tree holds earlier rounds' files: the
  ;; curator would promote those to verify unchanged. The phase skips it and
  ;; retries the turn, as for a cut turn.
  (doseq [[on-disk curate] {"earlier rounds' files"
                            (fn [_]
                              (response/success {:code/files [{:path "src/earlier_round.clj"
                                                               :content "(ns earlier-round)"
                                                               :action :create}]}
                                                {:metrics {:tokens 25 :duration-ms 50}}))
                            "no files" mock-curator-no-files}]
    (testing (str "a thrown turn with " on-disk " on disk")
      (let [curated (atom false)]
        (with-redefs [agent/create-implementer
                      (fn [_] (agent/create-base-agent
                               {:role :implementer
                                :system-prompt "test"
                                :invoke-fn (fn [_ _] (throw (ex-info "stream read failed" {})))
                                :validate-fn (fn [_] {:valid? true})
                                :repair-fn (fn [output _ _] output)}))
                      agent/curate-implement-output (fn [m] (reset! curated true) (curate m))]
          (let [interceptor (phase/get-phase-interceptor {:phase :implement})
                enter-result ((:enter interceptor)
                              (assoc (create-base-context) :phase-config {:phase :implement}))
                final-result ((:leave interceptor) enter-result)]
            (is (false? @curated) "the thrown turn's tree is not curated")
            (is (= "stream read failed" (get-in enter-result [:phase :result :error :message])))
            (is (not (get-in enter-result [:phase :result :degraded-handoff?])))
            (is (= :retrying (get-in final-result [:phase :status]))
                "the phase retries the turn within its iteration budget")))))))

(deftest ^{:stratum 2} implement-handles-agent-exception-test
  (testing "implement phase handles agent exceptions gracefully"
    (with-redefs [agent/create-implementer (fn [_] {:type :mock-implementer})
                  agent/invoke (fn [_ _ _]
                                (throw (ex-info "Implementation failed"
                                               {:reason :llm-timeout})))
                  agent/curate-implement-output mock-curator-error]
      (let [ctx (create-base-context)
            ctx-with-config (assoc ctx :phase-config {:phase :implement})
            interceptor (phase/get-phase-interceptor {:phase :implement})
            result ((:enter interceptor) ctx-with-config)]
        
        ;; impl-result wins because curator's mock doesn't set :curator/no-files-written
        ;; terminal code, so the cond falls through to (not (succeeded? impl-result)).
        (is (= false (get-in result [:phase :result :success]))
            "Result should indicate failure (response/failure shape from caught exception)")

        (is (some? (get-in result [:phase :result :error]))
            "Error should be captured in result")

        (is (= "Implementation failed"
               (get-in result [:phase :result :error :message]))
            "Error message should be preserved")))))

(deftest ^{:stratum 2} leave-implement-marks-a-thrown-turn-usage-unknown-test
  (testing "an implementer turn that threw records unknown usage, not a measured 0 (#2378)"
    (with-redefs [agent/create-implementer
                  (fn [_] (agent/create-base-agent
                           {:role :implementer
                            :system-prompt "test"
                            :invoke-fn (fn [_ _] (throw (InterruptedException. "watchdog")))
                            :validate-fn (fn [_] {:valid? true})
                            :repair-fn (fn [output _ _] output)}))
                  agent/curate-implement-output mock-curator-error]
      (let [interceptor (phase/get-phase-interceptor {:phase :implement})
            entered ((:enter interceptor) (assoc (create-base-context)
                                                 :phase-config {:phase :implement}))
            left ((:leave interceptor) entered)]
        (is (= 0 (get-in left [:phase :metrics :tokens])))
        (is (true? (get-in left [:phase :metrics :usage-unavailable?])))))))

;; Interceptor Leave Tests
(deftest ^{:stratum 2} leave-implement-records-metrics-test
  (testing "leave-implement records duration and token metrics"
    (with-redefs [agent/create-implementer (fn [_] {:type :mock-implementer})
                  agent/invoke (fn [_ _ _]
                                (response/success mock-code-artifact
                                                {:tokens 1500 :duration-ms 3000}))
                  agent/curate-implement-output mock-curator-success]
      (let [ctx (create-base-context)
            ctx-with-config (assoc ctx :phase-config {:phase :implement})
            interceptor (phase/get-phase-interceptor {:phase :implement})
            enter-result ((:enter interceptor) ctx-with-config)
            final-result ((:leave interceptor) enter-result)]
        
        (is (= :completed (get-in final-result [:phase :status]))
            "Phase status should be completed")
        
        (is (number? (get-in final-result [:phase :duration-ms]))
            "Duration should be recorded")
        
        (is (= 1500 (get-in final-result [:phase :metrics :tokens]))
            "Token metrics should be recorded")

        (is (not (contains? (get-in final-result [:phase :metrics]) :cost-usd))
            "an agent that reported no cost gets no made-up cost")

        (is (= 0.0 (get-in final-result [:execution/metrics :cost-usd]))
            "unknown cost adds nothing to the execution total")

        (is (= :implement (first (get-in final-result [:execution :phases-completed])))
            "Implement should be added to phases-completed")))))

(deftest ^{:stratum 2} leave-implement-preserves-curated-artifact-test
  (testing "successful implement preserves curated artifact on the outer phase map for downstream review"
    (with-redefs [agent/create-implementer (fn [_] {:type :mock-implementer})
                  agent/invoke (fn [_ _ _]
                                 (response/success nil {:tokens 200 :duration-ms 500}))
                  agent/curate-implement-output
                  (fn [_]
                    (response/success {:code/files [{:path "src/core.clj"
                                                     :content "(ns core)"
                                                     :action :create}]
                                       :code/summary "curated artifact"
                                       :code/scope-deviations []}
                                      {:metrics {:tokens 200 :duration-ms 500}}))]
      (let [ctx (create-base-context)
            ctx-with-config (assoc ctx :phase-config {:phase :implement})
            interceptor (phase/get-phase-interceptor {:phase :implement})
            enter-result ((:enter interceptor) ctx-with-config)
            final-result ((:leave interceptor) enter-result)]
        (is (= "curated artifact" (get-in final-result [:phase :artifact :code/summary])))
        (is (= ["src/core.clj"] (get-in final-result [:phase :artifact :code/file-paths])))
        (is (= :success (get-in final-result [:phase :result :status]))
            "The persisted phase result stays lightweight")
        (is (= [:codex/consultation]
               (keys (get-in final-result [:phase :result :output])))
            "Serialized code does not go back into the environment-model
             result — only consultation provenance survives (gap instrument
             reads it from the durable record)")
        (is (nil? (get-in final-result [:phase :artifact :code/files]))
            "Serialized code should not be persisted on the outer phase artifact")))))

(deftest ^{:stratum 2} leave-implement-does-not-count-failed-phase-as-completed-test
  (testing "failed implement does not append to :execution/phases-completed"
    (with-redefs [agent/create-implementer (fn [_] {:type :mock-implementer})
                  agent/invoke (fn [_ _ _]
                                 (response/error "LLM timeout" {:tokens 0 :duration-ms 5000}))
                  agent/curate-implement-output mock-curator-error]
      (let [ctx (-> (create-base-context)
                    (assoc-in [:phase :iterations] 8))
            ctx-with-config (assoc ctx :phase-config {:phase :implement})
            interceptor (phase/get-phase-interceptor {:phase :implement})
            enter-result ((:enter interceptor) ctx-with-config)
            final-result ((:leave interceptor) enter-result)]
        (is (= :failed (get-in final-result [:phase :status])))
        (is (empty? (get-in final-result [:execution :phases-completed] []))
            "Failed implement must not be counted as completed")))))

(deftest ^{:stratum 2} enter-implement-attaches-consultation-on-failure-test
  (testing "a failed implement still carries :codex/consultation on its
            result — the gap instrument must not ledger a consulted
            failure as one that never consulted (the release-phase
            review finding, applied here)"
    (with-redefs [agent/create-implementer (fn [_] {:type :mock-implementer})
                  agent/invoke (fn [_ _ _]
                                 (response/error "LLM timeout" {:tokens 0 :duration-ms 5000}))
                  agent/curate-implement-output mock-curator-error]
      (let [ctx (-> (create-base-context)
                    (assoc :phase-config {:phase :implement}))
            interceptor (phase/get-phase-interceptor {:phase :implement})
            enter-result ((:enter interceptor) ctx)
            c (get-in enter-result [:phase :result :output :codex/consultation])]
        (is (map? c) "consultation marker present on the failed result")
        (is (contains? c :status))))))

(deftest ^{:stratum 2} leave-implement-rejects-already-implemented-after-review-feedback-test
  (testing "already-implemented after review feedback fails closed instead of skipping"
    (with-redefs [agent/create-implementer (fn [_] {:type :mock-implementer})
                  agent/invoke (fn [_ _ _]
                                 {:status :already-implemented
                                  :output {:code/id (random-uuid)
                                           :code/files []
                                           :code/summary "No changes needed"}
                                  :metrics {:tokens 25 :duration-ms 250}})
                  agent/curate-implement-output mock-curator-error]
      (let [ctx (-> (create-base-context)
                    (assoc-in [:execution/phase-results :review :result :output :review/feedback]
                              ["Blocking issue still unresolved"]))
            ctx-with-config (assoc ctx :phase-config {:phase :implement})
            interceptor (phase/get-phase-interceptor {:phase :implement})
            enter-result ((:enter interceptor) ctx-with-config)
            final-result ((:leave interceptor) enter-result)]
        (is (= :failed (get-in final-result [:phase :status])))
        (is (= "Implement returned :already-implemented after prior review or verify failures without producing a repair artifact"
               (get-in final-result [:phase :error :message])))
        (is (empty? (get-in final-result [:execution :phases-completed] [])))))))

(deftest ^{:stratum 2} leave-implement-preserves-verified-already-implemented-noop-test
  (testing "already-implemented survives curator no-files when the task is already satisfied"
    (with-redefs [agent/create-implementer (fn [_] {:type :mock-implementer})
                  agent/invoke (fn [_ _ _]
                                 {:status :already-implemented
                                  :output {:code/id (random-uuid)
                                           :code/files []
                                           :code/summary "Behavioral harness already exists"}
                                  :summary "Behavioral harness already exists"
                                  :metrics {:tokens 25 :duration-ms 250}})
                  agent/curate-implement-output mock-curator-error]
      (let [ctx (create-base-context)
            ctx-with-config (assoc ctx :phase-config {:phase :implement})
            interceptor (phase/get-phase-interceptor {:phase :implement})
            enter-result ((:enter interceptor) ctx-with-config)
            final-result ((:leave interceptor) enter-result)]
        (is (= :already-implemented (get-in enter-result [:phase :result :status])))
        (is (= :already-implemented (get-in final-result [:phase :status])))
        (is (= :already-implemented (get-in final-result [:phase :skipped-reason])))
        (is (= "Behavioral harness already exists"
               (get-in final-result [:phase :result :summary])))
        (is (nil? (get-in final-result [:phase :error])))
        (is (= [:implement] (get-in final-result [:execution :phases-completed])))))))

(deftest ^{:stratum 2} enter-implement-arms-watchdog-and-classifies-stall-test
  (testing "a silently stalled agent stream is detected, killed, and re-coded as retriable"
    (let [;; agent/invoke blocks (no chunks emitted) until the watchdog kill
          ;; interrupts the phase thread; then it unwinds into the failure path.
          invoked? (atom false)
          interrupted? (atom false)]
      (with-redefs [agent/create-implementer (fn [_] {:type :mock-implementer})
                    agent/invoke (fn [_ _ _]
                                   (reset! invoked? true)
                                   (try
                                     ;; Block far longer than the watchdog
                                     ;; threshold + first check interval.
                                     (Thread/sleep 15000)
                                     (response/success nil {:tokens 0})
                                     (catch InterruptedException _e
                                       (reset! interrupted? true)
                                       (throw (ex-info "stream killed"
                                                       {:reason :interrupted})))))
                    agent/curate-implement-output mock-curator-no-files]
        (let [ctx (-> (create-base-context)
                      ;; An event-stream makes create-streaming-callback return a
                      ;; non-nil on-chunk, which is what arms the watchdog (a
                      ;; non-streaming run has no chunk ping-source by design).
                      (assoc :event-stream (es/create-event-stream {:sinks []}))
                      (assoc-in [:user-config :self-healing :agent/stream-gap-threshold-ms] 1)
                      ;; Tiny check interval so the watchdog fires near-instantly
                      ;; instead of waiting the 5s default — keeps the suite fast.
                      (assoc-in [:user-config :self-healing :agent/stream-check-interval-ms] 10)
                      (assoc-in [:user-config :llm :backend] :echo)
                      (assoc :phase-config {:phase :implement}))
              interceptor (phase/get-phase-interceptor {:phase :implement})
              result ((:enter interceptor) ctx)]
          (is @invoked? "agent/invoke ran")
          (is @interrupted? "the watchdog interrupted the blocked stream")
          (is (true? (get-in result [:phase :watchdog-state :stalled?]))
              "ctx carries the stall outcome for leave-implement")
          (is (pos? (get-in result [:phase :watchdog-state :stall/gap-duration-ms]))
              "measured gap is recorded")
          (is (not= :curator/no-files-written
                    (get-in result [:phase :result :error :data :code]))
              "stalled result must NOT be the terminal no-files verdict")
          (is (= :agent-stalled
                 (get-in result [:phase :result :error :data :code]))
              "stalled result is re-coded as :agent-stalled"))))))

(deftest ^{:stratum 2} leave-implement-stall-is-retriable-and-reports-reason-test
  (testing "a stalled watchdog state yields a non-terminal status and :agent-stalled reason"
    (let [result {:status :error
                  :error {:message "stream killed"
                          :data {:code :agent-stalled}}
                  :metrics {:tokens 0 :duration-ms 0}}
          ctx (-> (create-base-context)
                  (assoc :phase {:name :implement
                                 :agent :implementer
                                 :status :running
                                 :iterations 1
                                 :budget {:iterations 8}
                                 :started-at (System/currentTimeMillis)
                                 :result result
                                 :watchdog-state {:stalled? true
                                                  :stall/gap-duration-ms 120000}}))
          final-ctx (implement/leave-implement ctx)]
      ;; Not the terminal :failed — the phase should retry.
      (is (not= :failed (get-in final-ctx [:phase :status]))
          "a stalled run must not terminate as :failed")
      ;; The runner's :workflow/phase-completed reads the reason from here.
      (is (= :agent-stalled (get-in final-ctx [:phase :phase/termination-reason])))
      (is (= 120000 (get-in final-ctx [:phase :stall/gap-duration-ms]))))))

(deftest ^{:stratum 2} rate-limit-classification-survives-consultation-normalization-test
  (testing "a specialized-agent failure whose scalar :output carries a
            rate-limit message still classifies as rate-limited after
            attach-consultation wraps the scalar under :agent/raw-output
            (the round-2 review finding on #1825)"
    (with-redefs [agent/create-implementer (fn [_] {:type :mock-implementer})
                  agent/invoke (fn [_ _ _]
                                 {:status :error
                                  :output "HTTP 429 Too Many Requests — quota exhausted"
                                  :error {:message nil}
                                  :metrics {:tokens 0 :duration-ms 100}})
                  agent/curate-implement-output mock-curator-error]
      (let [ctx (-> (create-base-context)
                    (assoc :phase-config {:phase :implement}))
            interceptor (phase/get-phase-interceptor {:phase :implement})
            enter-result ((:enter interceptor) ctx)
            final-result ((:leave interceptor) enter-result)]
        (is (= "HTTP 429 Too Many Requests — quota exhausted"
               (get-in final-result [:phase :result :output :agent/raw-output]))
            "scalar output preserved under :agent/raw-output")
        (is (true? (get-in final-result [:phase :error :rate-limited?]))
            "rate-limit classifier reads through the normalized shape")))))

(deftest ^{:stratum 2} build-implement-task-threads-gate-failures-test
  (testing "a prior denied attempt's structured gate errors reach the new
            task via :execution/phase-results (the [:phase ...] channel is
            cleared every step and must not be relied on)"
    (let [failures [{:gate :stale-references
                     :errors [{:message "':skipped' still referenced by: bb.edn"}]}]
          ctx (-> (create-base-context)
                  (assoc-in [:execution/phase-results :implement :phase/gate-failures]
                            failures))
          {:keys [task]} (implement/build-implement-task ctx)]
      (is (= failures (:task/gate-failures task)))))
  (testing "verify's gate denial (:tests-pass on the verify result) rides the
            same channel, after any implement denial"
    (let [implement-failures [{:gate :stale-references
                               :errors [{:message "':skipped' still referenced"}]}]
          verify-failures    [{:gate :tests-pass
                               :errors [{:type :tests-failed
                                         :message "1 test failed"
                                         :failures [{:test "t" :location "t.clj:1"}]}]}]
          ctx (-> (create-base-context)
                  (assoc-in [:execution/phase-results :implement :phase/gate-failures]
                            implement-failures)
                  (assoc-in [:execution/phase-results :verify :phase/gate-failures]
                            verify-failures))
          {:keys [task]} (implement/build-implement-task ctx)]
      (is (= (into implement-failures verify-failures) (:task/gate-failures task)))))
  (testing "no prior denial -> key absent"
    (let [{:keys [task]} (implement/build-implement-task (create-base-context))]
      (is (not (contains? task :task/gate-failures))))))

(deftest ^{:stratum 2} a-dag-task's-files-and-criteria-reach-the-implementer-test
  ;; Linux dogfood run 18: the plan gave task A the ADR path in its files
  ;; and acceptance criteria; the implementer, shown neither, picked
  ;; another name, and review (scoped to the planned path) blocked.
  (testing "given a DAG sub-workflow input → the task carries its files and
            criteria, and the prompt shows each one"
    (let [{files :files-in-scope criteria :task/acceptance-criteria} dag-task-input
          ctx (update (create-base-context) :execution/input merge dag-task-input)
          {:keys [task]} (implement/build-implement-task ctx)
          text (agent/implementer-task->text task)]
      (is (= files (:task/files-in-scope task)))
      (is (= criteria (:task/acceptance-criteria task)))
      (doseq [line (concat (map pr-str files) criteria)]
        (is (str/includes? text (str "- " line))))))
  (testing "given a hand-written plan's lone-string criterion → the prompt
            renders it as one criterion"
    (let [criterion (first (:task/acceptance-criteria dag-task-input))
          ctx (update (create-base-context) :execution/input merge
                      (assoc dag-task-input :task/acceptance-criteria criterion))
          {:keys [task]} (implement/build-implement-task ctx)]
      (is (str/includes? (agent/implementer-task->text task) (str "- " criterion)))))
  (testing "given an input with neither, empty ones (a DAG task's default
            criteria are []), or a hand-written plan's scalars → neither
            key, and no throw"
    (doseq [input-extra [{} {:files-in-scope [] :task/acceptance-criteria []}
                         {:files-in-scope :all :task/acceptance-criteria 3}]]
      (let [ctx (update (create-base-context) :execution/input merge input-extra)
            {:keys [task]} (implement/build-implement-task ctx)]
        (is (not (contains? task :task/files-in-scope)))
        (is (not (contains? task :task/acceptance-criteria))))))
  (testing "given a spec run's scope, which the CLI runner nests under
            :context → no task paths (they are reference files there)"
    (let [ctx (assoc-in (create-base-context) [:execution/input :context :files-in-scope]
                        (:files-in-scope dag-task-input))
          {:keys [task]} (implement/build-implement-task ctx)]
      (is (not (contains? task :task/files-in-scope))))))

(deftest ^{:stratum 2} build-implement-task-puts-failing-tests-in-front-test
  ;; Series 8 (2026-09-04): head 30 + tail 25 lines of a 6,681-line run
  ;; carried no FAIL block; the implementer re-ran the suite itself and
  ;; blamed unrelated timeout noise, five times, to the redirect cap.
  (testing "verify's FAIL blocks lead the excerpt and their names ride on
            :test-results, however long the raw run"
    (let [filler (str/join "\n" (repeat 3000 "Ran 3 tests containing 4 assertions.\n0 failures, 0 errors."))
          failure {:kind :fail
                   :test "recording-is-a-no-op-without-a-configured-codex"
                   :location "gap_wiring_test.clj:106"
                   :detail "expected: {:skipped 0}\n  actual: {:torn-lines 0}"}
          ctx (assoc-in (create-base-context) [:execution/phase-results :verify]
                        {:result {:status :error
                                  :summary "Tests failed: 1 failure(s), 0 error(s)"
                                  :metrics {:pass-count 10 :fail-count 1
                                            :failures [failure] :test-output filler}}})
          {:keys [task]} (implement/build-implement-task ctx)
          {:keys [test-results test-output]} (:task/verify-failures task)]
      (is (= ["recording-is-a-no-op-without-a-configured-codex"] (:failing-tests test-results)))
      (is (str/starts-with? test-output
                            "FAIL in (recording-is-a-no-op-without-a-configured-codex) (gap_wiring_test.clj:106)"))
      (is (str/includes? test-output "actual: {:torn-lines 0}"))
      (is (str/includes? test-output "lines omitted")
          "the head/tail excerpt still follows the blocks")))
  (testing "no failure blocks -> the excerpt alone, no :failing-tests key"
    (let [ctx (assoc-in (create-base-context) [:execution/phase-results :verify]
                        {:result {:status :error :summary "Tests failed: 0 failure(s), 1 error(s)"
                                  :metrics {:pass-count 0 :fail-count 1 :test-output "boom"}}})
          {:keys [task]} (implement/build-implement-task ctx)
          {:keys [test-results test-output]} (:task/verify-failures task)]
      (is (= "boom" test-output))
      (is (not (contains? test-results :failing-tests))))))

(deftest ^{:stratum 2} gate-denial-evidence-reaches-the-rendered-prompt-test
  (testing "end to end: a stored denied attempt -> build-implement-task ->
            agent task->text renders the gate-denial section with the
            token and file — the chain the repair loop depends on"
    (let [failures [{:gate :stale-references
                     :errors [{:message "':skipped' was removed by this change but is still referenced by: bb.edn"}]}]
          ctx (-> (create-base-context)
                  (assoc-in [:execution/phase-results :implement :phase/gate-failures]
                            failures))
          {:keys [task]} (implement/build-implement-task ctx)
          text (agent/implementer-task->text task)]
      (is (clojure.string/includes? text "Gate denial"))
      (is (clojure.string/includes? text "[stale-references]"))
      (is (clojure.string/includes? text "bb.edn")))))

(deftest ^{:stratum 2} implement-gate-warnings-reach-the-rendered-prompt-test
  (let [implement-warnings [{:gate :stale-references
                             :warnings [{:message "`:a/key` is still read by src/b.clj"}]}]
        ctx (-> (create-base-context)
                (assoc-in [:execution/phase-results :implement :phase/gate-warnings]
                          implement-warnings)
                (assoc-in [:execution/phase-results :verify :phase/gate-warnings]
                          [{:gate :policy-verify :warnings [{:message "outside the forms"}]}]))
        {:keys [task]} (implement/build-implement-task ctx)
        text (agent/implementer-task->text task)]
    (testing "given implement's prior attempt passed with warnings → the task
              and its prompt carry them"
      (is (= implement-warnings (:task/gate-warnings task)))
      (is (clojure.string/includes? text "[stale-references] `:a/key` is still read by src/b.clj")))
    (testing "given verify's policy warnings → they stay out of the prompt"
      (is (not (clojure.string/includes? text "outside the forms")))))
  (testing "given no prior warnings → no :task/gate-warnings"
    (is (not (contains? (:task (implement/build-implement-task (create-base-context)))
                        :task/gate-warnings)))))

(deftest ^{:stratum 2} earlier-gate-denials-reach-the-rendered-prompt-test
  ;; Linux dogfood finding 40: policy-verify denied a throw at namespace
  ;; load, then a silent config fallback; with only the latest denial in
  ;; view the next attempt threw again, until the redirect cap.
  (let [throw-denial    (gate-denial :policy-verify "throw at namespace load")
        fallback-denial (gate-denial :policy-verify "invalid config silently ignored")
        ctx (-> (create-base-context)
                (assoc-in [:execution/phase-results :verify :phase/gate-failures]
                          fallback-denial)
                (assoc :execution/gate-failure-history
                       (mapv verify-round [throw-denial fallback-denial throw-denial])))
        {:keys [task]} (implement/build-implement-task ctx)
        text (agent/implementer-task->text task)]
    (testing "given three denied rounds → the latest stays current; the earlier
              one rides its own key, once, without the latest"
      (is (= fallback-denial (:task/gate-failures task)))
      (is (= throw-denial (:task/earlier-gate-failures task))))
    (testing "given earlier denials → the prompt renders both rounds"
      (is (clojure.string/includes? text "throw at namespace load"))
      (is (clojure.string/includes? text "invalid config silently ignored"))))
  (testing "given a history holding only the latest denial → no earlier key"
    (let [denial (gate-denial :tests-pass "1 test failed")
          ctx (-> (create-base-context)
                  (assoc-in [:execution/phase-results :verify :phase/gate-failures] denial)
                  (assoc :execution/gate-failure-history [(verify-round denial)]))
          {:keys [task]} (implement/build-implement-task ctx)]
      (is (= denial (:task/gate-failures task)))
      (is (not (contains? task :task/earlier-gate-failures))))))

(deftest ^{:stratum 2} earlier-gate-denials-are-compared-per-error-test
  (testing "given one gate's rounds [A B], [A], then [B] current → A once
            as earlier, B only as current"
    (let [current (gate-denial :policy-verify "B")
          rounds  [(gate-denial :policy-verify "A" "B")
                   (gate-denial :policy-verify "A")
                   current]
          ctx (-> (create-base-context)
                  (assoc-in [:execution/phase-results :verify :phase/gate-failures] current)
                  (assoc :execution/gate-failure-history (mapv verify-round rounds)))
          {:keys [task]} (implement/build-implement-task ctx)]
      (is (= current (:task/gate-failures task)))
      (is (= (gate-denial :policy-verify "A") (:task/earlier-gate-failures task))))))

(deftest ^{:stratum 2} leave-implement-max-total-cut-routes-as-backend-timeout-test
  ;; 2026-09-04 trap-bench series 9: the implementer used to promote files
  ;; written before a :max-total cut and the phase reported success. The
  ;; implementer now fails such a turn with the timeout envelope intact;
  ;; this pins the phase side — retriable within the iteration budget,
  ;; then the terminal :implement/backend-timeout verdict.
  (let [cut-result {:status :error
                    :error {:message "Adaptive timeout: Hard timeout: exceeded 1800000ms limit (type: hard-limit, elapsed: 1800042ms)"
                            :data {:type "adaptive_timeout"
                                   :timeout {:type :hard-limit
                                             :elapsed-ms 1800042
                                             :max-ms 1800000}
                                   :llm/terminated-by :max-total
                                   :partial-files ["components/codex-gap/deps.edn"]}}
                    :metrics {:tokens 8000 :duration-ms 1800042}}
        ctx-at (fn [iterations]
                 (-> (create-base-context)
                     (assoc :phase {:name :implement
                                    :agent :implementer
                                    :status :running
                                    :iterations iterations
                                    :budget {:iterations 3}
                                    :started-at (System/currentTimeMillis)
                                    :result cut-result})))]
    (testing "within the iteration budget the cut is retriable — never a success"
      (let [final-ctx (implement/leave-implement (ctx-at 1))]
        (is (not= :completed (get-in final-ctx [:phase :status])))
        (is (not= :failed (get-in final-ctx [:phase :status])))
        (is (nil? (get-in final-ctx [:phase :verdict])))))
    (testing "at the iteration budget the cut is the terminal :implement/backend-timeout"
      (let [final-ctx (implement/leave-implement (ctx-at 3))]
        (is (= :failed (get-in final-ctx [:phase :status])))
        (is (= :implement/backend-timeout (get-in final-ctx [:phase :verdict])))))))

(deftest ^{:stratum 2} leave-implement-retries-a-cut-turn-its-gates-denied-test
  ;; Gates run on error results too, and a gate can deny a cut turn:
  ;; :stale-references reads the worktree, where the partial work still is.
  ;; The denial must not end the phase: the cut turn was never curated, and
  ;; the turn is retried.
  (doseq [[cut-by data] [[:max-turns {:num-turns 50}]
                         [:max-total {:type "adaptive_timeout"
                                      :timeout {:type :hard-limit
                                                :elapsed-ms 1800042
                                                :max-ms 1800000}
                                      :llm/terminated-by :max-total}]]]
    (testing (str cut-by " cut with a gate denial")
      (let [ctx (-> (create-base-context)
                    (assoc :phase {:name :implement
                                   :agent :implementer
                                   :status :running
                                   :phase/status :failed
                                   :phase/gate-errors [{:gate :syntax
                                                        :errors [{:message "No artifact"}]}]
                                   :iterations 1
                                   :budget {:iterations 3}
                                   :started-at (System/currentTimeMillis)
                                   :result {:status :error
                                            :error {:message "Implement turn cut before it finished"
                                                    :data (assoc data
                                                                 :implementer/cut-by cut-by
                                                                 :partial-files ["src/core.clj"])}
                                            :metrics {:tokens 8000 :duration-ms 1000}}}))
            final-ctx (implement/leave-implement ctx)]
        (is (= :retrying (get-in final-ctx [:phase :status])))
        (is (nil? (get-in final-ctx [:phase :verdict])))))))

(deftest ^{:stratum 2} a-cancelled-run-skips-the-curator-test
  (testing "a cancelled agent turn gets no curator"
    (let [curated (atom false)]
      (with-redefs [agent/create-implementer (fn [_] {:type :mock-implementer})
                    agent/invoke (fn [_ _ _] (response/failure (ex-info "run cancelled" {})))
                    agent/curate-implement-output (fn [m] (reset! curated true) (mock-curator-success m))]
        (let [ctx (-> (create-base-context)
                      (assoc :phase-config {:phase :implement})
                      (assoc-in [:execution/opts :control-state] (doto (es/create-control-state) es/cancel!)))
              result ((:enter (phase/get-phase-interceptor {:phase :implement})) ctx)]
          (is (false? @curated))
          (is (= :run-stopped (get-in result [:phase :result :error :data :code])))))))
  (testing "an agent turn that succeeded before the cancel is still curated, so its work is kept"
    (let [curated (atom false)]
      (with-redefs [agent/create-implementer (fn [_] {:type :mock-implementer})
                    agent/invoke (fn [_ _ _] (response/success nil {:tokens 800 :duration-ms 1500}))
                    agent/curate-implement-output (fn [m] (reset! curated true) (mock-curator-success m))]
        (let [ctx (-> (create-base-context)
                      (assoc :phase-config {:phase :implement})
                      (assoc-in [:execution/opts :control-state] (doto (es/create-control-state) es/cancel!)))
              result ((:enter (phase/get-phase-interceptor {:phase :implement})) ctx)]
          (is (true? @curated))
          (is (not= :run-stopped (get-in result [:phase :result :error :data :code]))))))))

(deftest ^{:stratum 2} a-cancel-during-the-curator-is-recorded-with-the-agents-spend-test
  (let [enter (fn [curate]
                (let [cs (es/create-control-state)]
                  (with-redefs [agent/create-implementer (fn [_] {:type :mock-implementer})
                                agent/invoke (fn [_ _ _] (response/success nil {:tokens 800 :duration-ms 1500}))
                                agent/curate-implement-output (fn [m] (es/cancel! cs) (curate m))]
                    ((:enter (phase/get-phase-interceptor {:phase :implement}))
                     (-> (create-base-context)
                         (assoc :phase-config {:phase :implement})
                         (assoc-in [:execution/opts :control-state] cs))))))]
    (testing "a curator that fails after the cancel ends the phase as stopped, keeping the agent's spend"
      (let [result (enter mock-curator-error)]
        (is (= :run-stopped (get-in result [:phase :result :error :data :code])))
        (is (= 800 (get-in result [:phase :result :metrics :tokens])))))
    (testing "a curator that succeeded keeps its work: the cancel came after it was done"
      (let [result (enter mock-curator-success)]
        (is (not= :run-stopped (get-in result [:phase :result :error :data :code])))))))

(use-fixtures :each
  (fn [f]
    (phase/reset-phase-loader!)
    (try
      (binding [loader/phase-loader-config-resource phase-test-config-resource]
        (f))
      (finally
        (phase/reset-phase-loader!)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.phase-software-factory.implement-test)
  :leave-this-here)
