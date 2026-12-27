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
(ns ai.miniforge.llm.usage-ledger-test
  "A client created with a usage ledger counts every call it completes,
   streaming or not, so a run can report its whole LLM consumption, not
   only the agent's own calls (#2378)."
  (:require
   [clojure.string :as str]
   [clojure.test :refer [deftest testing is]]
   [cheshire.core :as json]
   [ai.miniforge.llm.cost-estimate :as cost-estimate]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.llm.protocols.impl.llm-client :as llm-client]
   [ai.miniforge.llm.protocols.impl.llm-client.capsule-exec :as capsule-exec]
   [ai.miniforge.llm.protocols.impl.llm-client.responses :as responses]
   [ai.miniforge.llm.protocols.impl.llm-client.system-prompt :as system-prompt]
   [ai.miniforge.llm.usage-ledger :as usage-ledger]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} turn-usage
  "The usage each streamed Codex turn reports; arbitrary but distinct."
  {:input_tokens 100 :output_tokens 20})

(def ^{:stratum 0} buffered-answer
  "A buffered Codex call's output with an answer but no turn.completed,
   so no usage is reported."
  (json/generate-string {:type "item.completed"
                         :item {:id "item_0" :type "agent_message" :text "buffered answer"}}))

(deftest ^{:stratum 0} record-folds-calls-tokens-and-cost-test
  (testing "tokens and cost add; every response is a call"
    (is (= {:calls 2 :tokens 150 :cost-usd 0.25}
           (reduce usage-ledger/record usage-ledger/empty-totals
                   [{:tokens 100 :cost-usd 0.2} {:tokens 50 :cost-usd 0.05}]))))
  (testing "a call refused before its CLI started is no call, and leaves the totals as they were"
    (is (= usage-ledger/empty-totals
           (usage-ledger/record usage-ledger/empty-totals {:success false :not-started? true}))))
  (testing "tokens with no cost leave the cost a lower bound"
    (is (true? (:cost-unavailable?
                (usage-ledger/record usage-ledger/empty-totals {:tokens 10})))))
  (testing "unreported usage leaves tokens and cost lower bounds"
    (let [totals (usage-ledger/record usage-ledger/empty-totals
                                      {:success false :usage-unavailable? true})]
      (is (= 1 (:calls totals)))
      (is (zero? (:tokens totals)))
      (is (true? (:tokens-unavailable? totals)))
      (is (true? (:cost-unavailable? totals)))))
  (testing "unreported usage with a reported cost: the cost stays exact"
    (let [totals (usage-ledger/record usage-ledger/empty-totals
                                      {:success true :cost-usd 0.42 :usage-unavailable? true})]
      (is (true? (:tokens-unavailable? totals)))
      (is (not (contains? totals :cost-unavailable?)))
      (is (= 0.42 (:cost-usd totals)))))
  (testing "a failed call that reported no usage is unknown usage, not an exact 0"
    (let [totals (usage-ledger/record usage-ledger/empty-totals
                                      {:success false :error {:message "exit 1"}})]
      (is (true? (:tokens-unavailable? totals)))
      (is (true? (:cost-unavailable? totals)))))
  (testing "a failed call missing a count is a lower bound; its reported cost stays exact"
    (let [totals (usage-ledger/record usage-ledger/empty-totals
                                      {:success false :usage {:input-tokens 70} :tokens 70
                                       :cost-usd 0.03})]
      (is (true? (:tokens-unavailable? totals)))
      (is (not (contains? totals :cost-unavailable?)))))
  (testing "a failed call with complete usage and a cost is exact"
    (is (= {:calls 1 :tokens 90 :cost-usd 0.04}
           (usage-ledger/record usage-ledger/empty-totals
                                {:success false :usage {:input-tokens 70 :output-tokens 20}
                                 :tokens 90 :cost-usd 0.04}))))
  (testing "a partial cost marked on the response stays a lower bound"
    (let [totals (usage-ledger/record usage-ledger/empty-totals
                                      {:success true :tokens 10 :cost-usd 0.02
                                       :usage {:input-tokens 7 :output-tokens 3}
                                       :usage-unavailable? true :cost-unavailable? true})]
      (is (= 0.02 (:cost-usd totals)))
      (is (true? (:cost-unavailable? totals)))))
  (testing "a cache-only call with no cost is not free"
    (is (true? (:cost-unavailable?
                (usage-ledger/record usage-ledger/empty-totals
                                     {:success true :tokens 0
                                      :usage {:input-tokens 0 :output-tokens 0
                                              :cache-read-input-tokens 5000}})))))
  (testing "a call that spent nothing marks nothing"
    (is (= {:calls 1 :tokens 0 :cost-usd 0.0}
           (usage-ledger/record usage-ledger/empty-totals {:tokens 0}))))
  (testing "no ledger: the response passes through untouched"
    (is (= {:tokens 5} (usage-ledger/record! nil {:tokens 5})))))

(deftest ^{:stratum 0} llm-success-marks-only-unreported-usage-test
  (testing "no usage map, or an empty one, is unreported"
    (is (true? (:usage-unavailable? (responses/llm-success "ok"))))
    (is (true? (:usage-unavailable? (responses/llm-success "ok" {:usage {}})))))
  (testing "a usage map missing a count is a lower bound, nil counts included"
    (let [resp (responses/llm-success "ok" {:usage {:output-tokens 5}})]
      (is (true? (:usage-unavailable? resp)))
      (is (= 5 (:tokens resp))))
    (is (true? (:usage-unavailable? (responses/llm-success "ok" {:usage {:input-tokens nil
                                                                         :output-tokens 5}})))))
  (testing "a reported zero is a measurement"
    (is (not (contains? (responses/llm-success "ok" {:usage {:input-tokens 0 :output-tokens 0}})
                        :usage-unavailable?)))))

(deftest ^{:stratum 0} record-usage-adds-a-call-made-outside-a-client-test
  (let [ledger (llm/create-usage-ledger)]
    (llm/record-usage! ledger {:tokens 13689})
    (is (= 13689 (:tokens (llm/usage-totals ledger))))
    (is (= 1 (:calls (llm/usage-totals ledger))))))

(defn ^{:stratum 0} blank-stream-client
  "A Codex client on `ledger` whose streamed call exits 0 with blank
   stdout, so it is retried without streaming."
  [ledger]
  (llm/create-client {:backend :codex
                      :usage-ledger ledger
                      :stream-exec-fn (fn [_cmd _on-line _opts] {:out "" :err "" :exit 0})}))

(deftest ^{:stratum 0} a-first-invocation-keeps-its-reported-cost-test
  (let [result-line (json/generate-string {:type "result" :subtype "success"
                                           :result "" :total_cost_usd 0.02})
        priced-retry {:success true :content "retried" :tokens 10 :cost-usd 0.01
                      :usage {:input-tokens 7 :output-tokens 3}}
        stream-call (fn [ledger on-chunk]
                      (with-redefs [llm-client/complete-impl (fn [_ _] priced-retry)]
                        (llm/complete-stream
                         (llm/create-client
                          {:backend :claude
                           :usage-ledger ledger
                           :stream-exec-fn (fn [_cmd on-line _opts]
                                             (on-line result-line)
                                             {:out result-line :err "" :exit 0})})
                         {:prompt "one"} on-chunk)))]
    (testing "an empty Claude result that reported its cost keeps it in the ledger"
      (let [ledger (llm/create-usage-ledger)
            resp (stream-call ledger (fn [_] nil))
            totals (llm/usage-totals ledger)]
        (is (= 2 (:calls totals)))
        (testing "the first invocation's cost is counted once"
          (is (< (Math/abs (- 0.03 (:cost-usd totals))) 1e-9))
          (is (= 10 (:tokens totals))))
        (is (true? (:tokens-unavailable? totals)))
        (is (not (contains? totals :cost-unavailable?)))
        (is (< (Math/abs (- 0.03 (:cost-usd resp))) 1e-9) "the response carries both costs")))
    (testing "a final callback that throws after the retry keeps both invocations' usage"
      (let [ledger (llm/create-usage-ledger)
            throwing-callback (fn [chunk]
                                (when (= "retried" (:content chunk))
                                  (throw (IllegalStateException. "callback"))))]
        (is (thrown? IllegalStateException (stream-call ledger throwing-callback)))
        (let [totals (llm/usage-totals ledger)]
          (is (= 2 (:calls totals)) "no third, unknown call")
          (is (= 10 (:tokens totals)))
          (is (< (Math/abs (- 0.03 (:cost-usd totals))) 1e-9))
          (is (not (contains? totals :cost-unavailable?))))))))

(def ^{:stratum 0} measured-response
  "A buffered or HTTP call's response that reported its usage and cost."
  {:success true :content "done" :tokens 12 :cost-usd 0.004
   :usage {:input-tokens 10 :output-tokens 2}})

(defn ^{:stratum 0} throwing-callback
  "An on-chunk callback that always throws."
  [_chunk]
  (throw (IllegalStateException. "callback")))

(deftest ^{:stratum 0} a-rate-limited-run-keeps-its-reported-usage-test
  (testing "a Claude run that worked, then printed the limit notice, keeps its usage and cost"
    (let [ledger (llm/create-usage-ledger)
          notice "You've hit your limit - resets 7pm (America/Los_Angeles)"
          result-line (json/generate-string {:type "result" :result notice :total_cost_usd 0.05
                                             :usage {:input_tokens 900 :output_tokens 100}})
          client (llm/create-client {:backend :claude
                                     :usage-ledger ledger
                                     :stream-exec-fn (fn [_cmd on-line _opts]
                                                       (on-line result-line)
                                                       {:out result-line :err "" :exit 0})})
          resp (llm/complete-stream client {:prompt "one"} (fn [_] nil))]
      (is (= "rate_limit" (get-in resp [:error :type])))
      (is (= 1000 (:tokens resp)))
      (is (= 0.05 (:cost-usd resp)))
      (is (= {:calls 1 :tokens 1000 :cost-usd 0.05} (llm/usage-totals ledger))))))

(deftest ^{:stratum 0} the-ledger-counts-the-cli-call-not-the-prompt-file-test
  (let [result-line (json/generate-string {:type "result" :result "done" :total_cost_usd 0.42
                                           :usage {:input_tokens 1000 :output_tokens 40}})
        claude-client (fn [ledger]
                        (llm/create-client
                         {:backend :claude
                          :model "claude-sonnet-4-6"
                          :usage-ledger ledger
                          :stream-exec-fn (fn [_cmd on-line _opts]
                                            (on-line result-line)
                                            {:out result-line :err "" :exit 0})}))
        request {:prompt "one" :system "You are terse."}]
    (testing "a call whose system prompt goes by file is counted once"
      (let [ledger (llm/create-usage-ledger)]
        (llm/complete-stream (claude-client ledger) request (fn [_] nil))
        (is (= {:calls 1 :tokens 1040 :cost-usd 0.42} (llm/usage-totals ledger)))))
    (testing "a failed prompt-file write starts no CLI: nothing is counted"
      (let [ledger (llm/create-usage-ledger)]
        (with-redefs-fn {#'system-prompt/write-system-prompt-file!
                         (fn [_] (throw (java.io.IOException. "disk full")))}
          #(is (thrown? java.io.IOException
                        (llm/complete-stream (claude-client ledger) request (fn [_] nil)))))
        (is (zero? (:calls (llm/usage-totals ledger))))))))

(deftest ^{:stratum 0} a-capsule-call-that-never-started-is-not-counted-test
  (let [capsule (fn [& {:as overrides}]
                  (merge {:executor ::executor :env-id "env-1" :workdir "/workspace"
                          :execute!  (fn [_ _ _ _] {:ok? true :data {:stdout "" :exit-code 0}})
                          :exec-argv (fn [_ _ _ _] {:ok? true :data {:argv ["true"]}})
                          :copy-to!  (fn [_ _ _ _] {:ok? true :data {}})
                          :write-session-files!  (fn [_ _ id _] {:ok? true :data {:dir (str "/s/" id)}})
                          :remove-session-files! (fn [_ _ _] {:ok? true :data {}})
                          :session-dir (fn [id] (str "/s/" id))}
                         overrides))
        totals (fn [call! cap]
                 (let [ledger (llm/create-usage-ledger)
                       client (llm/create-client {:backend :claude
                                                  :usage-ledger ledger
                                                  :exec-fn (capsule-exec/capsule-exec-fn cap)
                                                  :stream-exec-fn (capsule-exec/capsule-stream-exec-fn cap)})]
                   (is (false? (:success (call! client))))
                   (llm/usage-totals ledger)))
        calls [["complete" #(llm/complete % {:prompt "p" :system "You are terse."})]
               ["complete-stream" #(llm/complete-stream % {:prompt "p" :system "You are terse."} (fn [_] nil))]]]
    (doseq [[label call!] calls
            [why cap] [["a failed prompt copy" (capsule :copy-to! (fn [_ _ _ _] {:ok? false :error {:message "full"}}))]
                       ["no session directory" (dissoc (capsule) :session-dir)]
                       ["an unsupported session write"
                        (capsule :write-session-files! (fn [_ _ _ _] {:ok? false :error {:message "unsupported"}}))]]]
      (testing (str "given " label " on a capsule client and " why " → no call is counted")
        (is (= usage-ledger/empty-totals (totals call! cap)))))
    (testing "given a capsule stream with no exec argv → no call is counted"
      (is (= usage-ledger/empty-totals
             (totals (second (second calls))
                     (capsule :exec-argv (fn [_ _ _ _] {:ok? false :error {:message "no pod"}}))))))
    (testing "given a buffered capsule call the executor failed → counted, its usage unknown: the CLI may have run"
      (let [t (totals (second (first calls)) (capsule :execute! (fn [_ _ _ _] {:ok? false :error {:message "gone"}})))]
        (is (= 1 (:calls t)))
        (is (true? (:tokens-unavailable? t)))))))

(defn ^{:stratum 0} claude-stream-client
  "A Claude client on `ledger` whose stream emits `lines`."
  [ledger lines]
  (llm/create-client {:backend :claude
                      :usage-ledger ledger
                      :stream-exec-fn (fn [_cmd on-line _opts]
                                        (run! on-line lines)
                                        {:out (str/join "\n" lines) :err "" :exit 0})}))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-buffered-backend-callback-that-throws-keeps-the-usage-test
  (testing "a non-streaming CLI backend's response is recorded before the final callback"
    (let [ledger (llm/create-usage-ledger)
          client (llm/create-client {:backend :echo :usage-ledger ledger})]
      (with-redefs [llm-client/complete-impl (fn [_ _] measured-response)]
        (is (thrown? IllegalStateException
                     (llm/complete-stream client {:prompt "one"} throwing-callback))))
      (is (= {:calls 1 :tokens 12 :cost-usd 0.004} (llm/usage-totals ledger))))))

(deftest ^{:stratum 1} an-http-callback-that-throws-keeps-the-usage-test
  (testing "an HTTP backend's response is recorded before the final callback"
    (let [ledger (llm/create-usage-ledger)
          client (llm/create-client {:backend :anthropic-api :usage-ledger ledger})]
      (with-redefs [llm-client/http-complete (fn [_ _ _] measured-response)]
        (is (false? (:success (llm/complete-stream client {:prompt "one"} throwing-callback)))
            "the HTTP path returns the callback's failure as a stream error"))
      (is (= {:calls 1 :tokens 12 :cost-usd 0.004} (llm/usage-totals ledger))))))

(deftest ^{:stratum 1} an-empty-stream-retry-counts-both-invocations-test
  (testing "the empty streamed call and its buffered retry are two calls"
    (let [ledger (llm/create-usage-ledger)
          started (json/generate-string {:type "thread.started" :thread_id "t"})
          client (llm/create-client
                  {:backend :codex
                   :usage-ledger ledger
                   :stream-exec-fn (fn [_cmd on-line _opts]
                                     (on-line started)
                                     {:out started :err "" :exit 0})
                   :exec-fn (fn
                              ([_cmd] {:out buffered-answer :err "" :exit 0})
                              ([_cmd _opts] {:out buffered-answer :err "" :exit 0}))})
          resp (llm/complete-stream client {:prompt "one"} (fn [_] nil))]
      (is (:success resp))
      (is (= 2 (:calls (llm/usage-totals ledger))))
      (is (true? (:tokens-unavailable? (llm/usage-totals ledger)))))))

(defn ^{:stratum 1} ledger-client
  "A Codex client on `ledger`: streaming calls emit `lines`; buffered
   calls answer with `buffered-answer`, reporting no usage."
  [ledger lines]
  (llm/create-client
   {:backend :codex
    :usage-ledger ledger
    :stream-exec-fn (fn [_cmd on-line _opts]
                      (run! on-line lines)
                      {:out (str/join "\n" lines) :err "" :exit 0})
    :exec-fn (fn
               ([_cmd] {:out buffered-answer :err "" :exit 0})
               ([_cmd _opts] {:out buffered-answer :err "" :exit 0}))}))

(def ^{:stratum 1} streamed-turn
  "One completed `codex exec` turn, as JSONL lines."
  (mapv json/generate-string
        [{:type "item.completed" :item {:id "item_0" :type "agent_message" :text "Done."}}
         {:type "turn.completed" :usage turn-usage}]))

(deftest ^{:stratum 1} a-blank-first-invocation-is-unknown-usage-test
  (testing "blank stdout is unreported usage, not a measured 0, though the retry reports its own"
    (let [ledger (llm/create-usage-ledger)]
      (with-redefs [llm-client/complete-impl
                    (fn [_ _] {:success true :content "retried" :tokens 10 :cost-usd 0.01
                               :usage {:input-tokens 7 :output-tokens 3}})]
        (llm/complete-stream (blank-stream-client ledger) {:prompt "one"} (fn [_] nil)))
      (is (= 2 (:calls (llm/usage-totals ledger))))
      (is (= 10 (:tokens (llm/usage-totals ledger))))
      (is (true? (:tokens-unavailable? (llm/usage-totals ledger)))))))

(deftest ^{:stratum 1} a-throwing-retry-still-counts-both-invocations-test
  (testing "the first invocation is recorded before a retry that throws"
    (let [ledger (llm/create-usage-ledger)]
      (with-redefs [llm-client/complete-impl
                    (fn [_ _] (throw (InterruptedException. "watchdog")))]
        (is (thrown? InterruptedException
                     (llm/complete-stream (blank-stream-client ledger) {:prompt "one"}
                                          (fn [_] nil)))))
      (is (= 2 (:calls (llm/usage-totals ledger))))
      (is (true? (:tokens-unavailable? (llm/usage-totals ledger)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-client-with-a-ledger-counts-every-call-test
  (testing "streaming and buffered calls through one client are all counted"
    (let [ledger (llm/create-usage-ledger)
          client (ledger-client ledger streamed-turn)]
      (llm/complete-stream client {:prompt "one"} (fn [_] nil))
      (llm/complete-stream client {:prompt "two"} (fn [_] nil))
      (llm/chat client "three")
      (let [totals (llm/usage-totals ledger)
            per-turn (+ (:input_tokens turn-usage) (:output_tokens turn-usage))]
        (is (= 3 (:calls totals)))
        (is (= (* 2 per-turn) (:tokens totals)))
        (testing "the buffered call reported no usage: the totals are lower bounds"
          (is (true? (:tokens-unavailable? totals)))
          (is (true? (:cost-unavailable? totals))))))))

(deftest ^{:stratum 2} reported-usage-leaves-the-totals-exact-test
  (testing "streamed calls that all reported their usage carry no unavailable mark"
    (let [ledger (llm/create-usage-ledger)
          client (ledger-client ledger streamed-turn)]
      (llm/complete-stream client {:prompt "one"} (fn [_] nil))
      (is (not (contains? (llm/usage-totals ledger) :tokens-unavailable?))))))

(deftest ^{:stratum 2} a-client-without-a-ledger-is-unchanged-test
  (let [resp (llm/complete-stream (ledger-client nil streamed-turn) {:prompt "one"} (fn [_] nil))]
    (is (:success resp))
    (is (= (+ (:input_tokens turn-usage) (:output_tokens turn-usage)) (:tokens resp)))))

(deftest ^{:stratum 2} a-final-callback-that-throws-keeps-the-measured-usage-test
  (testing "the stream completed and reported its usage before the final callback threw"
    (let [ledger (llm/create-usage-ledger)
          client (ledger-client ledger streamed-turn)
          final-chunk-throws (fn [chunk]
                               ;; Only the final chunk carries :timeout.
                               (when (contains? chunk :timeout)
                                 (throw (IllegalStateException. "callback"))))]
      (is (thrown? IllegalStateException
                   (llm/complete-stream client {:prompt "one"} final-chunk-throws)))
      (let [totals (llm/usage-totals ledger)]
        (is (= 1 (:calls totals)))
        (is (= (+ (:input_tokens turn-usage) (:output_tokens turn-usage)) (:tokens totals)))
        (is (not (contains? totals :tokens-unavailable?)))))))

(deftest ^{:stratum 2} a-callback-that-throws-mid-stream-keeps-what-was-reported-test
  (let [throw-when (fn [pred] (fn [chunk]
                                (when (pred chunk)
                                  (throw (IllegalStateException. "callback")))))
        totals-after-throw (fn [make-client on-chunk]
                             (let [ledger (llm/create-usage-ledger)]
                               (is (thrown? IllegalStateException
                                            (llm/complete-stream (make-client ledger)
                                                                 {:prompt "one"} on-chunk)))
                               (llm/usage-totals ledger)))]
    (testing "a throw on Codex's :done? chunk keeps the final usage exact"
      (let [totals (totals-after-throw (fn [ledger] (ledger-client ledger streamed-turn))
                                       (throw-when :done?))]
        (is (= 1 (:calls totals)))
        (is (= (+ (:input_tokens turn-usage) (:output_tokens turn-usage)) (:tokens totals)))
        (is (not (contains? totals :tokens-unavailable?)))))
    (testing "a throw on Claude's :done? chunk keeps the final usage and reported cost"
      (let [result (json/generate-string {:type "result" :result "done" :total_cost_usd 0.02
                                          :usage {:input_tokens 40 :output_tokens 4}})
            totals (totals-after-throw (fn [ledger] (claude-stream-client ledger [result]))
                                       (throw-when :done?))]
        (is (= {:calls 1 :tokens 44 :cost-usd 0.02} totals))))
    (testing "a throw on :done? with exact usage and no reported cost keeps the table estimate"
      (let [model "claude-sonnet-4-6"
            usage {:input-tokens 40 :output-tokens 4}
            result (json/generate-string {:type "result" :result "done"
                                          :usage {:input_tokens 40 :output_tokens 4}})
            ledger (llm/create-usage-ledger)]
        (is (thrown? IllegalStateException
                     (llm/complete-stream (claude-stream-client ledger [result])
                                          {:prompt "one" :model model}
                                          (throw-when :done?))))
        (is (= {:calls 1 :tokens 44 :cost-usd (cost-estimate/known-estimate usage model)}
               (llm/usage-totals ledger)))
        (is (pos? (:cost-usd (llm/usage-totals ledger))) "the model is priced")))
    (testing "a throw before the final usage keeps per-message usage as a lower bound"
      (let [message (json/generate-string
                     {:type "assistant"
                      :message {:id "msg_1" :content [{:type "text" :text "partial"}]
                                :usage {:input_tokens 50 :output_tokens 5}}})
            totals (totals-after-throw (fn [ledger] (claude-stream-client ledger [message]))
                                       (throw-when (comp seq :delta)))]
        (is (= 1 (:calls totals)))
        (is (= 55 (:tokens totals)))
        (is (true? (:tokens-unavailable? totals)))))))

(deftest ^{:stratum 2} a-call-that-throws-is-counted-as-unknown-usage-test
  (testing "an interrupted stream rethrows, and the ledger counts the call as unknown usage"
    (let [ledger (llm/create-usage-ledger)
          client (llm/create-client
                  {:backend :codex
                   :usage-ledger ledger
                   :stream-exec-fn (fn [_cmd on-line _opts]
                                     (run! on-line (butlast streamed-turn))
                                     (throw (InterruptedException. "watchdog")))})]
      (is (thrown? InterruptedException
                   (llm/complete-stream client {:prompt "one"} (fn [_] nil))))
      (is (= {:calls 1 :tokens 0 :cost-usd 0.0
              :tokens-unavailable? true :cost-unavailable? true}
             (llm/usage-totals ledger)))))
  (testing "no ledger: the throw still propagates"
    (is (thrown? IllegalStateException
                 (usage-ledger/record-call! nil (fn [_] (throw (IllegalStateException. "read"))))))))
