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
(ns ai.miniforge.agent-worker.native-test
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-worker.fixtures :as fx]
   [ai.miniforge.agent-worker.interface :as worker]
   [ai.miniforge.agent-worker.native-fixtures :as nf]
   [ai.miniforge.agent-worker.native.command :as command]
   [ai.miniforge.agent-worker.native.settings :as settings]
   [ai.miniforge.agent-worker.native.turn :as turn]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} prompt "Make the failing test pass.")

(def ^{:stratum 0} claude-result
  "A final stream-json frame as the Claude CLI writes it."
  "{\"type\":\"result\",\"session_id\":\"native-7\",\"result\":\"done\",\"total_cost_usd\":0.25,\"usage\":{\"input_tokens\":10,\"output_tokens\":20}}")

(def ^{:stratum 0} claude-result-cached
  "A result frame whose input is mostly the prompt cache, written apart from input_tokens."
  "{\"type\":\"result\",\"session_id\":\"native-8\",\"result\":\"done\",\"total_cost_usd\":0.5,\"usage\":{\"input_tokens\":10,\"cache_creation_input_tokens\":100,\"cache_read_input_tokens\":1000,\"output_tokens\":20}}")

(def ^{:stratum 0} codex-completed-cached
  "A turn.completed event whose cached_input_tokens are already part of input_tokens."
  "{\"type\":\"turn.completed\",\"usage\":{\"input_tokens\":30,\"cached_input_tokens\":25,\"output_tokens\":40}}")

(defn- ^{:stratum 0} claude-message
  "An assistant frame as the Claude CLI writes it, one per content block."
  [id input output]
  (str "{\"type\":\"assistant\",\"message\":{\"id\":\"" id "\",\"content\":[{\"type\":\"text\",\"text\":\"x\"}],"
       "\"usage\":{\"input_tokens\":" input ",\"output_tokens\":" output "}}}"))

(def ^{:stratum 0} claude-init
  "The init frame the Claude CLI writes first, naming its session."
  "{\"type\":\"system\",\"subtype\":\"init\",\"session_id\":\"native-9\"}")

(def ^{:stratum 0} codex-completed
  "A turn.completed event as `codex exec --json` writes it: tokens, no cost."
  "{\"type\":\"turn.completed\",\"usage\":{\"input_tokens\":30,\"output_tokens\":40}}")

(defn- ^{:stratum 0} reason [result] (anomaly/subtype result))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} usage-after
  "The usage a `kind` worker reports once its first turn wrote `stream`."
  [kind stream]
  (let [w (nf/native-world kind nil)
        session (fx/start! w (fx/config kind) 1 prompt)]
    (nf/write-stream! w stream)
    (worker/usage (:wc w) (:acting w) session)))

(deftest ^{:stratum 1} test-the-native-config-is-validated-when-read
  (let [shipped @settings/native-config
        claude-capabilities [:agent-worker/native :worker/claude :native/capabilities]
        bad-timeout (settings/validated settings/config-resource (assoc shipped :agent-worker/command-timeout-ms -1))
        no-budget (settings/validated settings/config-resource (update-in shipped claude-capabilities dissoc :capabilities/budget))
        codex-capabilities [:agent-worker/native :worker/codex :native/capabilities]
        codex-claims (fn [k v] (settings/validated settings/config-resource (assoc-in shipped (conj codex-capabilities k) v)))]
    (testing "given the shipped settings → valid"
      (is (not (anomaly/anomaly? shipped))))
    (testing "given a bad timeout or a missing capability → refused, naming the key"
      (is (= :anomalies.agent-worker/native-config-invalid (reason bad-timeout) (reason no-budget)))
      (is (contains? (get-in bad-timeout [:anomaly/data :errors]) :agent-worker/command-timeout-ms))
      (is (some? (get-in no-budget [:anomaly/data :errors :agent-worker/native :worker/claude]))))
    (testing "given Codex claiming a budget or steering its command line ignores → refused"
      (is (= :anomalies.agent-worker/native-config-invalid
             (reason (codex-claims :capabilities/budget :budget/observed))
             (reason (codex-claims :capabilities/steering :steering/between-turns)))))
    (testing "given a resource that is not EDN → refused, naming the read error, not thrown"
      (let [file (java.io.File/createTempFile "native" ".edn")]
        (.deleteOnExit file)
        (spit file "{:agent-worker/native")
        (let [unread (settings/parsed settings/config-resource (.toURL file))]
          (is (= :anomalies.agent-worker/native-config-invalid (reason unread)))
          (is (seq (get-in unread [:anomaly/data :errors :config/edn]))))))
    (testing "given Codex's settings under the Claude key → refused"
      (is (= :anomalies.agent-worker/native-config-invalid (reason (settings/validated settings/config-resource (assoc-in shipped (pop claude-capabilities) (get-in shipped (pop codex-capabilities))))))))))

(def ^{:stratum 1} claude-message-a (claude-message "msg-a" 3 2))

(def ^{:stratum 1} claude-message-b (claude-message "msg-b" 4 3))

(deftest ^{:stratum 1} test-claude-turn-runs-the-llm-backend-command-line
  (let [w (nf/native-world :worker/claude nil)
        session (fx/start! w (fx/config :worker/claude :config/model "claude-model") 1 prompt)
        launch (first (nf/launched-scripts w))]
    (is (str/ends-with? (:session/process-ref session) (str "#" nf/harness-pid)))
    (testing "given the Claude backend → its own flags, prompt on stdin, settings beside the turn"
      (is (str/includes? launch "'claude' '-p' '--output-format' 'stream-json'"))
      (is (str/includes? launch "'--input-format' 'text'"))
      (is (str/includes? launch (str "'--settings' '" nf/turn-dir "/settings.json'")))
      (is (str/includes? launch "'--model' 'claude-model'"))
      (is (str/includes? launch (str "'--mcp-config' '" nf/turn-dir "/mcp.json' '--strict-mcp-config'")))
      (is (not (str/includes? launch prompt))))
    (testing "given the allowed tools → only those built-ins; one left out, or an empty list, is not offered"
      (is (str/includes? launch "'--tools' 'Bash,Edit,Glob,Grep,Read,Write'"))
      (is (not (str/includes? launch "Agent")))
      (is (= ["--tools" ""] (take 2 (drop-while #(not= "--tools" %)
                                                (command/argv (assoc (settings/for-kind :worker/claude) :native/allowed-tools [])
                                                              (fx/config :worker/claude) nf/turn-dir nil))))))
    (testing "given the launch → its inputs staged apart from the turn, moved in only by the call that claims it"
      (is (str/starts-with? (nf/staged launch "prompt.txt") (str nf/turn-dir "/inputs-")))
      (is (= prompt (env/read-file (:ec w) (:acting w) (:lease w) (nf/staged launch "prompt.txt"))))
      (is (str/includes? (env/read-file (:ec w) (:acting w) (:lease w) (nf/staged launch "settings.json")) "Bash"))
      (is (= "{\"mcpServers\":{}}" (env/read-file (:ec w) (:acting w) (:lease w) (nf/staged launch "mcp.json")))))))

(deftest ^{:stratum 1} test-a-relative-workdir-is-invalid
  (is (= :invalid-input
         (:anomaly/type (fx/start! (nf/native-world :worker/claude nil) (fx/config :worker/claude :config/workdir "work") 1 prompt)))))

(deftest ^{:stratum 1} test-claude-usage-and-resume-come-from-its-stream
  (let [w (nf/native-world :worker/claude nil)
        session (fx/start! w (fx/config :worker/claude) 1 prompt)]
    (nf/write-stream! w claude-result)
    (is (= {:usage/status :usage/reported :usage/input-tokens 10 :usage/output-tokens 20 :usage/cost-usd 0.25}
           (worker/usage (:wc w) (:acting w) session)))
    (let [steered (worker/send-input! (:wc w) (:acting w) (:spend w) session "Now the docs.")]
      (is (= "native-7" (:session/native-id steered)))
      (is (str/includes? (last (nf/launched-scripts w)) "'--resume' 'native-7'")))))

(deftest ^{:stratum 1} test-codex-reports-tokens-without-cost-and-cannot-steer
  (let [w (nf/native-world :worker/codex nil)
        session (fx/start! w (fx/config :worker/codex) 1 prompt)]
    (is (str/includes? (first (nf/launched-scripts w)) "'codex' 'exec' '--json'"))
    (testing "given no profile → Codex keeps all it can do, as its environment confines it"
      (is (not-any? #(str/includes? (first (nf/launched-scripts w)) %) ["--disable" "read-only" "web_search" "agents.enabled"])))
    (nf/write-stream! w codex-completed)
    (is (= {:usage/status :usage/partial :usage/input-tokens 30 :usage/output-tokens 40 :usage/cost-usd nil}
           (worker/usage (:wc w) (:acting w) session)))
    (is (= :anomalies.agent-worker/steering-unsupported
           (reason (worker/send-input! (:wc w) (:acting w) (:spend w) session "More."))))))

(deftest ^{:stratum 1} test-governed-codex-launch-pins-the-gateway
  (let [url "https://model.fixture.invalid/v1"
        governed (worker/governed-codex-worker url)
        w (fx/world {:worker/codex governed} {} {:fake/exec-fn (partial nf/respond nil (atom 0))})
        session (fx/start! w (fx/config :worker/codex :config/model "fixture-model") 1 prompt)
        scripts (map nf/script-of (env/fake-commands (:provider w) (:namespace w)))
        launch (first (nf/launched-scripts w))]
    (is (str/ends-with? (:session/process-ref session) (str "#" nf/harness-pid)))
    (is (some #(str/includes? % "codex-cli 0.177.3") scripts))
    (is (some #(str/starts-with? % "test -n \"${MINIFORGE_MODEL_TOKEN:-}") scripts))
    (is (str/includes? launch (str "model_providers.miniforge.base_url=\"" url "\"")))
    (is (str/includes? launch "model_providers.miniforge.supports_websockets=false"))
    (is (str/includes? launch "model_providers.miniforge.request_max_retries=0"))
    (is (str/includes? launch "model_providers.miniforge.stream_max_retries=0"))
    (is (str/includes? launch "shell_environment_policy.exclude=[\"MINIFORGE_MODEL_TOKEN\"]"))
    (is (str/includes? launch "'--sandbox=workspace-write'"))
    (testing "given that profile → a shell, and no image tools, apps, web search or sub-agents"
      (is (not (str/includes? launch "shell_tool")))
      (doseq [off ["'--disable' 'view_image'" "'--disable' 'image_generation'" "'--disable' 'apps'"
                   "web_search=\"disabled\"" "agents.enabled=false"]]
        (is (str/includes? launch off))))
    (doseq [bad ["http://other.invalid/v1" "https://user@model.invalid/v1"
                 "https://model.invalid/v1?target=x" "https://model.invalid/v1#fragment"]]
      (is (= :invalid-input (:anomaly/type (worker/governed-codex-worker bad)))))))

(deftest ^{:stratum 1} test-read-and-status-failures-are-returned-not-masked
  (testing "given a status line that times out → inspect returns that failure, not an unknown state"
    (let [w (nf/native-world :worker/claude :status)
          session (fx/start! w (fx/config :worker/claude) 1 prompt)]
      (is (= :timeout (:anomaly/type (worker/inspect (:wc w) (:acting w) session))))))
  (testing "given a status line that exits nonzero → inspect and steering return status-failed with its stderr"
    (let [w (nf/native-world :worker/claude :status-exit)
          session (fx/start! w (fx/config :worker/claude) 1 prompt)
          inspected (worker/inspect (:wc w) (:acting w) session)]
      (is (= :anomalies.agent-worker/status-failed (reason inspected)))
      (is (= "sh: cannot read /proc" (get-in inspected [:anomaly/data :exec/stderr])))
      (is (= :anomalies.agent-worker/status-failed (reason (worker/send-input! (:wc w) (:acting w) (:spend w) session "Go on."))))))
  (testing "given a stream the provider reports not found while the environment shows something there → usage returns the read failure"
    (let [w (nf/native-world :worker/claude :stream-present)
          session (fx/start! w (fx/config :worker/claude) 1 prompt)]
      (is (= :not-found (:anomaly/type (worker/usage (:wc w) (:acting w) session))))))
  (testing "given a stream read that fails other than not-found → usage and steering return it"
    (let [w (nf/native-world :worker/claude nil)
          session (fx/start! w (fx/config :worker/claude) 1 prompt)
          unavailable (anomaly/anomaly :unavailable "environment unavailable" {})]
      (with-redefs [command/read-text (constantly unavailable)]
        (is (= :unavailable (:anomaly/type (worker/usage (:wc w) (:acting w) session))))
        (is (= :unavailable (:anomaly/type (worker/send-input! (:wc w) (:acting w) (:spend w) session "Go on."))))))))

(deftest ^{:stratum 1} test-a-launch-that-lost-the-claim-returns-the-turn-only-for-its-own-text
  (let [w (nf/native-world :worker/claude :claimed)
        binding {:worker/attempt 1}
        launch #(turn/launch! (settings/for-kind :worker/claude) (nf/handle w) (fx/config :worker/claude) %1 1 %2 nil)]
    (nf/ran! w nf/turn-dir binding prompt)
    (testing "given another launch claimed the turn with other text → refused, not that launch's session"
      (is (= :anomalies.agent-worker/turn-uncertain (reason (launch binding "Other text.")))))
    (testing "given it claimed the turn for another submission with the same text → refused"
      (is (= :anomalies.agent-worker/turn-uncertain (reason (launch (assoc binding :worker/run-id (random-uuid)) prompt)))))
    (testing "given it claimed the turn for this call → that launch's process"
      (is (= (str nf/turn-dir "#" nf/harness-pid) (:native/process-ref (launch binding prompt)))))))

(deftest ^{:stratum 1} test-a-turn-whose-launch-failed-after-starting-is-recovered-only-by-its-own-text
  (let [w (nf/native-world :worker/claude :launch-uncleared)
        session (fx/start! w (fx/config :worker/claude) 1 prompt)
        steer (fn [grant text] (worker/send-input! (:wc w) (:acting w) grant session text))
        second-launches #(count (filter (fn [s] (str/includes? s nf/second-turn-dir)) (nf/launched-scripts w)))]
    (nf/write-stream! w claude-result)
    (testing "given a steer whose harness started but whose call came back as a plain failure → marked may still run"
      (let [failed (steer (:spend w) "Go on.")]
        (is (= :fault (:anomaly/type failed)))
        (is (true? (get-in failed [:anomaly/data :call/may-still-run?])))))
    (nf/launched! w nf/second-turn-dir (:session/binding session) "Go on.")
    (testing "given other text → refused, since that turn runs the first text; nothing launched"
      (is (= :anomalies.agent-worker/turn-uncertain (reason (steer (:spend w) "Stop."))))
      (is (= 1 (second-launches))))
    (testing "given a launch of that turn with other text → refused, even without the record's uncertain turn"
      (is (= :anomalies.agent-worker/turn-uncertain
             (reason (turn/launch! (settings/for-kind :worker/claude) (nf/handle w) (fx/config :worker/claude)
                                   (:session/binding session) 2 "Stop." "native-7"))))
      (is (= 1 (second-launches))))
    (testing "given the same text and no spend grant any more → that turn, recovered under the lease alone"
      (let [steered (steer nil "Go on.")]
        (is (= 2 (:session/turn steered)))
        (is (= (str nf/second-turn-dir "#" nf/recovered-pid) (:session/process-ref steered))))
      (is (= 1 (second-launches))))))

(deftest ^{:stratum 1} test-a-turn-whose-launch-reply-was-lost-launches-once
  (let [w (nf/native-world :worker/claude :launch-reply)
        session (fx/start! w (fx/config :worker/claude) 1 prompt)
        steer (fn [grant text] (worker/send-input! (:wc w) (:acting w) grant session text))
        uncertain? #(true? (get-in % [:anomaly/data :call/may-still-run?]))
        second-launches #(count (filter (fn [s] (str/includes? s nf/second-turn-dir)) (nf/launched-scripts w)))]
    (nf/write-stream! w claude-result)
    (is (uncertain? (steer (:spend w) "Go on.")))
    (testing "given a retry whose launch line finds the turn claimed and no pid yet → still uncertain"
      (is (uncertain? (steer (:spend w) "Go on.")))
      (is (= 2 (second-launches))))
    (testing "given other text → refused, since the turn may be running the first"
      (is (= :anomalies.agent-worker/turn-uncertain (reason (steer (:spend w) "Stop."))))
      (is (= 2 (second-launches))))
    (testing "given the pid recorded and no spend grant any more → the same steer recovers the turn, nothing launched"
      (nf/launched! w nf/second-turn-dir (:session/binding session) "Stop.")
      (is (= :anomalies.agent-worker/turn-uncertain (reason (steer nil "Go on."))) "the turn runs another call's text")
      (nf/launched! w nf/second-turn-dir (:session/binding session) "Go on.")
      (let [steered (steer nil "Go on.")]
        (is (= (str nf/second-turn-dir "#" nf/recovered-pid) (:session/process-ref steered)))
        (is (= 2 (:session/turn steered)))
        (is (= "native-7" (:session/native-id steered)) "the id turn 1 reported, which the steer resumed")
        (is (not (anomaly/anomaly? (worker/inspect (:wc w) (:acting w) steered))) "the recovered turn is the recorded session")
        (testing "given the recovered turn ended before reporting its own id → the next steer still resumes it"
          (let [third (worker/send-input! (:wc w) (:acting w) (:spend w) steered "Finish.")]
            (is (= 3 (:session/turn third)))
            (is (str/includes? (last (nf/launched-scripts w)) "'--resume' 'native-7'")))))
      (is (= 2 (second-launches))))))

(deftest ^{:stratum 1} test-a-resumed-turn-gets-only-the-budget-earlier-turns-left
  (let [steer (fn [stream]
                (let [w (nf/native-world :worker/claude nil)
                      session (fx/start! w (fx/config :worker/claude :config/max-budget-usd 1) 1 prompt)]
                  (nf/write-stream! w stream)
                  [(worker/send-input! (:wc w) (:acting w) (:spend w) session "Go on.") (nf/launched-scripts w)]))]
    (testing "given a first turn that cost 0.25 of 1 → the second runs with 0.75"
      (let [[_ scripts] (steer claude-result)]
        (is (str/includes? (first scripts) "'--max-budget-usd' '1'"))
        (is (str/includes? (second scripts) "'--max-budget-usd' '0.75'"))))
    (testing "given earlier turns rewritten to valid costs whose sum passes a long → refused as spent, nothing thrown"
      (let [w (nf/native-world :worker/claude nil)
            session (fx/start! w (fx/config :worker/claude :config/max-budget-usd 1) 1 prompt)
            cost #(str/replace claude-result "0.25" %)]
        (nf/write-stream! w claude-result)
        (let [second (worker/send-input! (:wc w) (:acting w) (:spend w) session "Go on.")]
          (nf/write-stream! w (cost "9223372036854775807"))
          (env/write-file! (:ec w) (:acting w) (:lease w) (str nf/second-turn-dir "/out.jsonl") (cost "1"))
          (is (= :anomalies.agent-worker/budget-exhausted
                 (reason (worker/send-input! (:wc w) (:acting w) (:spend w) second "Go on."))))
          (is (= 2 (count (nf/launched-scripts w)))))))
    (testing "given a first turn that spent the whole budget → refused, nothing launched"
      (let [[steered scripts] (steer (str/replace claude-result "0.25" "1.0"))]
        (is (= :anomalies.agent-worker/budget-exhausted (reason steered)))
        (is (= 1 (count scripts)))))
    (testing "given a first turn that reported no cost, or a negative one → refused as unknown spend"
      (doseq [stream [(str claude-init "\n") (str/replace claude-result "0.25" "-5")]]
        (let [[steered scripts] (steer stream)]
          (is (= :anomalies.agent-worker/spend-unknown (reason steered)))
          (is (= 1 (count scripts))))))
    (testing "given a first turn whose result frame cannot be parsed → refused, naming the line"
      (let [[steered scripts] (steer (str claude-init "\n" (subs claude-result 0 40) "\n"))]
        (is (= :anomalies.agent-worker/stream-unparseable (reason steered)))
        (is (= 1 (count scripts)))))))

(deftest ^{:stratum 1} test-a-start-whose-launch-reply-was-lost-is-recovered-by-retrying
  (let [w (nf/native-world :worker/claude :start-reply)
        submission (fx/submission w (fx/config :worker/claude) 1 prompt)
        start (fn [grant] (worker/start! (:wc w) (:acting w) grant (:lease w) submission))
        uncertain? #(true? (get-in % [:anomaly/data :call/may-still-run?]))]
    (is (uncertain? (start (:spend w))))
    (testing "given a retry whose launch line prints no pid yet → still uncertain, so a later retry recovers"
      (is (uncertain? (start (:spend w))))
      (is (= 2 (count (nf/launched-scripts w)))))
    (testing "given the pid recorded for another call's prompt → refused, not adopted"
      (nf/launched! w nf/turn-dir (:submission/binding submission) "Other text.")
      (is (= :anomalies.agent-worker/turn-uncertain (reason (start nil)))))
    (testing "given the pid recorded for another submission's call with the same text → refused, not adopted"
      (nf/launched! w nf/turn-dir (assoc (:submission/binding submission) :worker/config-digest (apply str (repeat 64 "0"))) prompt)
      (is (= :anomalies.agent-worker/turn-uncertain (reason (start nil)))))
    (testing "given the pid recorded and no spend grant any more → recovered under the lease alone, nothing launched"
      (nf/launched! w nf/turn-dir (:submission/binding submission) prompt)
      (is (= (str nf/turn-dir "#" nf/recovered-pid) (:session/process-ref (start nil))))
      (is (= 2 (count (nf/launched-scripts w)))))))

(deftest ^{:stratum 1} test-a-launch-that-cannot-tell-whose-turn-is-recorded-may-still-run
  (let [w (nf/native-world :worker/claude :owner-unreadable)
        launch #(turn/launch! (settings/for-kind :worker/claude) (nf/handle w) (fx/config :worker/claude) {:worker/attempt 1} 1 prompt nil)
        pid! #(env/write-file! (:ec w) (:acting w) (:lease w) (str nf/turn-dir "/launch/pid") %)]
    (testing "given a recorded pid whose launch's owner key cannot be read → that failure, marked may still run"
      (pid! (str nf/recovered-pid "\n"))
      (let [failed (launch)]
        (is (= :not-found (:anomaly/type failed)))
        (is (true? (get-in failed [:anomaly/data :call/may-still-run?])))))
    (doseq [recorded ["x\n" "4343\n" "4343:100:42:00000000000000000000000000000001\n" "0.100\n" "1.100\n" "042.100\n"]]
      (testing (str "given a recorded identity that is not a pid and start time (" (str/trim recorded) ") → launch-failed, marked may still run")
        (pid! recorded)
        (let [failed (launch)]
          (is (= :anomalies.agent-worker/launch-failed (reason failed)))
          (is (true? (get-in failed [:anomaly/data :call/may-still-run?]))))))
    (is (empty? (nf/launched-scripts w)) "nothing launched")))

(deftest ^{:stratum 1} test-a-start-whose-launch-failed-after-starting-is-recovered-by-retrying
  (let [w (nf/native-world :worker/claude :start-uncleared)
        submission (fx/submission w (fx/config :worker/claude) 1 prompt)
        start (fn [grant] (worker/start! (:wc w) (:acting w) grant (:lease w) submission))
        failed (start (:spend w))]
    (testing "given a start whose harness started but whose call came back as a plain failure → marked may still run"
      (is (= :fault (:anomaly/type failed)))
      (is (true? (get-in failed [:anomaly/data :call/may-still-run?]))))
    (testing "given the pid recorded and no spend grant any more → the retry recovers the session, nothing launched"
      (nf/launched! w nf/turn-dir (:submission/binding submission) prompt)
      (is (= (str nf/turn-dir "#" nf/recovered-pid) (:session/process-ref (start nil))))
      (is (= 1 (count (nf/launched-scripts w)))))))

(deftest ^{:stratum 1} test-a-launch-whose-inputs-were-not-written-started-nothing
  (let [w (nf/native-world :worker/claude nil)
        unwritten (anomaly/anomaly :unavailable "write failed" {})
        failed (with-redefs [command/write! (constantly unwritten)] (fx/start! w (fx/config :worker/claude) 1 prompt))]
    (is (= :unavailable (:anomaly/type failed)))
    (is (nil? (get-in failed [:anomaly/data :call/may-still-run?])) "no launch command was sent")
    (is (empty? (nf/launched-scripts w)))))

(deftest ^{:stratum 1} test-a-launch-that-prints-no-pid-failed-but-may-have-started
  (doseq [missing [:pid :pid-exit]]
    (let [w (nf/native-world :worker/claude missing)
          submission (fx/submission w (fx/config :worker/claude) 1 prompt)
          start (fn [grant] (worker/start! (:wc w) (:acting w) grant (:lease w) submission))
          failed (start (:spend w))]
      (testing (str "given " missing " → launch-failed, marked may still run")
        (is (= :anomalies.agent-worker/launch-failed (reason failed)))
        (is (true? (get-in failed [:anomaly/data :call/may-still-run?]))))
      (testing (str "given " missing ", the pid recorded and no spend grant any more → the retry recovers the session")
        (nf/launched! w nf/turn-dir (:submission/binding submission) prompt)
        (is (= (str nf/turn-dir "#" nf/recovered-pid) (:session/process-ref (start nil))))
        (is (= 1 (count (nf/launched-scripts w))) "nothing launched again")))))

(deftest ^{:stratum 1} test-missing-harness-credential-or-cancel-tool-fails-preflight
  (doseq [missing [:cli :credential :cancel-tool]]
    (let [w (nf/native-world :worker/claude missing)
          refused (fx/start! w (fx/config :worker/claude) 1 prompt)]
      (is (= :anomalies.agent-worker/worker-preflight-failed (reason refused)))
      (is (empty? (nf/launched-scripts w))))))

(deftest ^{:stratum 1} test-a-session-id-that-is-not-a-non-blank-string-is-skipped
  (let [steered (fn [stream]
                  (let [w (nf/native-world :worker/claude nil)
                        session (fx/start! w (fx/config :worker/claude) 1 prompt)]
                    (nf/write-stream! w stream)
                    (worker/send-input! (:wc w) (:acting w) (:spend w) session "Go on.")))]
    (doseq [bad ["\"\"" "\"  \"" "7"]]
      (testing (str "given a result frame whose session id is " bad " → the next turn resumes the one the init frame named")
        (is (= "native-9" (:session/native-id (steered (str claude-init "\n" (str/replace claude-result "\"native-7\"" bad) "\n")))))))
    (testing "given no valid id on any frame → no session to resume, rather than one that fails its schema"
      (is (= :anomalies.agent-worker/native-session-unknown
             (reason (steered (str (str/replace claude-init "\"native-9\"" "\"\"") "\n"
                                   (str/replace claude-result "\"native-7\"" "7") "\n"))))))))

(deftest ^{:stratum 1} test-governed-usage-does-not-return-raw-diagnostics
  (let [governed (worker/governed-codex-worker "https://model.fixture.invalid/v1")
        w (fx/world {:worker/codex governed} {} {:fake/exec-fn (partial nf/respond nil (atom 0))})
        session (fx/start! w (fx/config :worker/codex) 1 prompt)
        secret (apply str (repeat 43 "A"))]
    (nf/write-stream! w (str secret "\n"))
    (let [result (worker/usage (:wc w) (:acting w) session)]
      (is (= :anomalies.agent-worker/stream-unparseable (reason result)))
      (is (= {:stream/line 1} (:anomaly/data result)))
      (is (not (str/includes? (pr-str result) secret))))
    (with-redefs [turn/read-stream (fn [& _] (anomaly/anomaly :fault secret {:output secret}))]
      (let [result (worker/usage (:wc w) (:acting w) session)]
        (is (= :fault (:anomaly/type result)))
        (is (not (str/includes? (pr-str result) secret)))))))

(deftest ^{:stratum 1} test-governed-inspection-does-not-return-raw-diagnostics
  (let [governed (worker/governed-codex-worker "https://model.fixture.invalid/v1")
        w (fx/world {:worker/codex governed} {} {:fake/exec-fn (partial nf/respond nil (atom 0))})
        session (fx/start! w (fx/config :worker/codex) 1 prompt)
        secret (apply str (repeat 43 "B"))]
    (with-redefs [turn/status (fn [& _] (anomaly/sub-anomaly :fault :anomalies.agent-worker/status-failed
                                                             secret {:exec/stderr secret}))]
      (let [result (worker/inspect (:wc w) (:acting w) session)]
        (is (= :anomalies.agent-worker/status-failed (reason result)))
        (is (= {} (:anomaly/data result)))
        (is (not (str/includes? (pr-str result) secret)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-cache-tokens-count-as-input-once
  (testing "given Claude's cache writes and reads → counted with its input"
    (is (= 1110 (:usage/input-tokens (usage-after :worker/claude claude-result-cached)))))
  (testing "given Codex's cached tokens → already inside its input, not added again"
    (is (= 30 (:usage/input-tokens (usage-after :worker/codex codex-completed-cached))))))

(deftest ^{:stratum 2} test-a-token-count-that-is-not-a-count-or-overflows-is-unknown
  (let [result #(str "{\"type\":\"result\",\"session_id\":\"native-7\",\"result\":\"done\",\"total_cost_usd\":0.25,\"usage\":{" % "}}")
        usage #(usage-after :worker/claude %)]
    (testing "given input and cache reads that sum past a long → input unknown, the rest reported, nothing thrown"
      (let [u (usage (result "\"input_tokens\":9223372036854775807,\"cache_read_input_tokens\":1,\"output_tokens\":20"))]
        (is (nil? (:usage/input-tokens u)))
        (is (= 20 (:usage/output-tokens u)))
        (is (= 0.25 (:usage/cost-usd u)))))
    (testing "given a negative or fractional count → that count unknown"
      (is (nil? (:usage/output-tokens (usage (result "\"input_tokens\":1,\"output_tokens\":-5")))))
      (is (nil? (:usage/input-tokens (usage (result "\"input_tokens\":1.5,\"output_tokens\":2"))))))
    (testing "given malformed present input or cache fields → the final aggregate is unknown"
      (doseq [fields ["\"input_tokens\":\"bad\",\"cache_read_input_tokens\":1000"
                      "\"input_tokens\":10,\"cache_creation_input_tokens\":null"
                      "\"input_tokens\":10,\"cache_read_input_tokens\":false"]]
        (let [u (usage (result (str fields ",\"output_tokens\":2")))]
          (is (nil? (:usage/input-tokens u)))
          (is (= 2 (:usage/output-tokens u))))))
    (testing "given a malformed final count without valid counts → do not use earlier messages"
      (let [u (usage (str/join "\n" [claude-message-a (result "\"input_tokens\":null")]))]
        (is (nil? (:usage/input-tokens u)))
        (is (nil? (:usage/output-tokens u)))
        (is (= 0.25 (:usage/cost-usd u)))))
    (testing "given a cut turn with one malformed per-message count → no partial input sum"
      (let [valid (claude-message "msg-x" 3 1)
            broken (str/replace (claude-message "msg-y" 4 2) "\"input_tokens\":4"
                                "\"input_tokens\":\"bad\",\"cache_read_input_tokens\":1000")
            u (usage (str/join "\n" [claude-init valid broken]))]
        (is (nil? (:usage/input-tokens u)))
        (is (= 3 (:usage/output-tokens u)))))
    (testing "given a cut turn whose per-message input sums past a long → input unknown, output summed"
      (let [u (usage (str/join "\n" [claude-init (claude-message "msg-x" 9223372036854775807 1) (claude-message "msg-y" 1 1)]))]
        (is (nil? (:usage/input-tokens u)))
        (is (= 2 (:usage/output-tokens u)))))))

(deftest ^{:stratum 2} test-a-cut-claude-turn-reports-its-per-message-tokens
  (let [w (nf/native-world :worker/claude nil)
        session (fx/start! w (fx/config :worker/claude) 1 prompt)]
    (nf/write-stream! w (str/join "\n" [claude-init claude-message-a claude-message-a claude-message-b]))
    (is (= {:usage/status :usage/partial :usage/input-tokens 7 :usage/output-tokens 5 :usage/cost-usd nil}
           (worker/usage (:wc w) (:acting w) session)))
    (testing "given no result frame → the next turn resumes the session the init frame named"
      (is (= "native-9" (:session/native-id (worker/send-input! (:wc w) (:acting w) (:spend w) session "Go on."))))
      (is (str/includes? (last (nf/launched-scripts w)) "'--resume' 'native-9'")))))

(deftest ^{:stratum 2} test-a-stream-line-the-parser-cannot-read-is-reported-unless-still-being-written
  (let [w (nf/native-world :worker/claude nil)
        session (fx/start! w (fx/config :worker/claude) 1 prompt)
        cut-result (subs claude-result 0 40)]
    (nf/write-stream! w (str/join "\n" [claude-init cut-result claude-message-a ""]))
    (testing "given a complete line that does not parse → the usage names it, not a partial count"
      (let [usage (worker/usage (:wc w) (:acting w) session)]
        (is (= :anomalies.agent-worker/stream-unparseable (reason usage)))
        (is (= 2 (get-in usage [:anomaly/data :stream/line])))))
    (testing "given that line → the session id still comes from the lines that parse"
      (is (= "native-9" (:session/native-id (worker/send-input! (:wc w) (:acting w) (:spend w) session "Go on."))))))
  (testing "given a last line with no newline yet → still being written, so the lines before it count"
    (is (= {:usage/status :usage/partial :usage/input-tokens 3 :usage/output-tokens 2 :usage/cost-usd nil}
           (usage-after :worker/claude (str/join "\n" [claude-init claude-message-a (subs claude-result 0 40)]))))))
