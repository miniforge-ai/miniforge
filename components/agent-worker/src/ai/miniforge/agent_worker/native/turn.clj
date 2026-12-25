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
(ns ai.miniforge.agent-worker.native.turn
  "One native turn's operations inside the environment: launch, status,
   cancel, preflight checks and reading the stream."
  (:require
   [ai.miniforge.agent-worker.messages :as msg]
   [ai.miniforge.agent-worker.native.command :as command]
   [ai.miniforge.agent-worker.native.governed-codex :as governed]
   [ai.miniforge.agent-worker.native.settings :as settings]
   [ai.miniforge.agent-worker.native.shell :as shell]
   [ai.miniforge.agent-worker.native.stream :as stream]
   [ai.miniforge.agent-worker.refusal :as refusal]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as content-hash]
   [ai.miniforge.llm.interface :as llm]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} succeeded? [result]
  (and (not (anomaly/anomaly? result)) (zero? (:exec/exit result))))

(defn- ^{:stratum 0} launch-failed
  "Why a launch printed no pid. One that found its turn claimed with no pid
   recorded yet may still start (`:call/may-still-run?`)."
  [result]
  (cond
    (anomaly/anomaly? result) result
    (= shell/claimed-exit (:exec/exit result))
    (anomaly/sub-anomaly :unavailable :anomalies.agent-worker/launch-in-flight
                         (msg/t :anomalies.agent-worker/launch-in-flight) {:call/may-still-run? true})
    :else (anomaly/sub-anomaly :fault :anomalies.agent-worker/launch-failed (msg/t :anomalies.agent-worker/launch-failed)
                               {:exec/exit (:exec/exit result)})))

(defn- ^{:stratum 0} dispatched
  "A launch command's pid, or its failure marked `:call/may-still-run?`:
   the command may have started the harness before it failed, as when the
   environment answers with its ledger's failure because it cannot clear the
   call's admission, the shell is killed after the start and exits nonzero,
   or the pid cannot be printed. A call to the environment that was refused
   before reaching the provider is marked conservatively too. A known
   credential refusal before calling the environment is not dispatched."
  [pid]
  (cond-> pid (anomaly/anomaly? pid) (assoc-in [:anomaly/data :call/may-still-run?] true)))

(defn- ^{:stratum 0} run-script! [handle script] (command/sh! handle (settings/timeout-ms) script))

(defn- ^{:stratum 0} launch-script! [native handle staging script]
  (if-let [credential! (:native/credential! native)]
    (let [token (credential!)]
      (if (governed/credential? token)
        (let [digest (content-hash/content-hash token)
              staged (command/write! handle (shell/turn-file staging "credential-id") digest)]
          (if (anomaly/anomaly? staged)
            {:launch/dispatched? false :launch/result staged}
            (let [answer (command/sh! handle (settings/timeout-ms) script (str token "\n"))]
              ;; Only the winning shell claim moves the digest beside the
              ;; process marker. The raw bearer still travels on stdin alone.
              {:launch/dispatched? true :launch/credential-id digest
               :launch/result (if (anomaly/anomaly? answer)
                                (anomaly/sub-anomaly :fault :anomalies.agent-worker/launch-failed
                                                     (msg/t :anomalies.agent-worker/launch-failed) {})
                                (-> answer
                                    (update :exec/stdout #(if (str/includes? (str %) token) "" %))
                                    (assoc :exec/stderr "")))})))
        {:launch/dispatched? false
         :launch/result (refusal/reason-anomaly :anomalies.agent-worker/worker-preflight-failed
                                                {:failures [:anomalies.agent-worker/credential-missing]
                                                 :call/retryable-before-dispatch? true})}))
    {:launch/dispatched? true :launch/result (command/sh! handle (settings/timeout-ms) script)}))

(defn- ^{:stratum 0} write-inputs!
  "Write the turn's prompt, its `turn-key` and, for a settings-file backend,
   its settings and empty MCP server list, into `dir`: a staging directory
   the launch moves into the turn only once it has claimed it."
  [native handle dir text key]
  (anomaly/let-ok [_ (command/write! handle (shell/turn-file dir "owner") key)
                   prompt (command/write! handle (shell/turn-file dir "prompt.txt") text)]
    (if (:native/settings-file? native)
      (anomaly/let-ok [_ (command/write! handle (shell/turn-file dir "settings.json") (command/settings-json native))]
        (command/write! handle (shell/turn-file dir "mcp.json") command/no-mcp-servers))
      prompt)))

(defn ^{:stratum 0} turn-key
  "Which call a launch was for: its submission's binding (run, task, lease,
   grant, config digest, attempt) and its text, as a digest the launch
   stages beside the prompt."
  [binding text]
  (content-hash/content-hash {:binding binding :text text}))

(defn- ^{:stratum 0} stream-text
  "A turn directory's stream text; a stream not written yet is empty, and any other read failure is returned."
  [handle dir]
  (or (command/read-present handle (settings/timeout-ms) (shell/turn-file dir "out.jsonl")) ""))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} own-launch
  "`found`, the launch the turn in `dir` records, when that launch staged
   `key`. Another key means another call holds the turn, with other text
   or another submission on the same lease, so it is refused as
   `turn-uncertain`. A key that cannot be read is returned marked
   `:call/may-still-run?`, since the launch it guards may be this call's."
  [native handle dir found key]
  (let [launched-key (command/read-present handle (settings/timeout-ms) (shell/turn-file dir "owner"))
        credential-id (when (and (= key launched-key) (:native/credential! native))
                        (command/read-present handle (settings/timeout-ms) (shell/turn-file dir "credential-id")))]
    (cond
      (anomaly/anomaly? launched-key) (dispatched launched-key)
      (not= key launched-key) (refusal/reason-anomaly :anomalies.agent-worker/turn-uncertain {})
      (anomaly/anomaly? credential-id) (dispatched credential-id)
      (and (:native/credential! native) (not (and (string? credential-id) (re-matches #"[0-9a-f]{64}" credential-id))))
      (dispatched (refusal/reason-anomaly :anomalies.agent-worker/turn-uncertain {}))
      :else (cond-> found credential-id (assoc :native/credential-id credential-id)))))

(defn- ^{:stratum 1} launched-pid
  "`{:launch/pid id :launch/claimed? b}` from a launch's output, the
   wrapper's pid with its start time (`shell/process-ref`), claimed when
   another launch held the turn and this one started nothing, or the
   anomaly saying it printed none."
  [result]
  (or (when-let [[_ pid claimed] (when (succeeded? result)
                                   (re-matches (re-pattern (str "(" shell/process-identity ")( claimed)?"))
                                               (str/trim (str (:exec/stdout result)))))]
        {:launch/pid pid :launch/claimed? (some? claimed)})
      (launch-failed result)))

(defn ^{:stratum 1} recorded-launch
  "The native references of the launch a turn's directory records, nil when
   it records none, or the anomaly when that cannot be read."
  [handle config attempt turn]
  (let [dir (shell/run-dir (:config/workdir config) attempt turn)
        recorded (command/read-present handle (settings/timeout-ms) (shell/turn-file dir shell/launch-pid))
        pid (when (string? recorded) (re-matches shell/process-identity (str/trim recorded)))]
    (cond
      (nil? recorded) nil
      (anomaly/anomaly? recorded) recorded
      (nil? pid) (launch-failed {:exec/exit 0})
      :else {:native/id nil :native/process-ref (shell/process-ref dir pid)})))

(defn- ^{:stratum 1} read-dir [native handle dir]
  (let [text (stream-text handle dir)]
    (if (anomaly/anomaly? text) text (stream/read-stream (:stream-parser (command/backend native)) text))))

(defn ^{:stratum 1} preflight-failures [native handle]
  (let [{:keys [cmd]} (command/backend native)
        governed? (some? (:native/governed-base-url native))
        credentials (if governed? [governed/credential-env] (llm/backend-credential-env (:native/backend native)))
        cli-probe (if governed?
                    (str "test \"$(" (shell/command-line [cmd "--version"]) ")\" = "
                         (shell/quote-arg governed/version-output))
                    (shell/present-script cmd))]
    (cond-> []
      (not (succeeded? (run-script! handle cli-probe)))
      (conj (if governed? :anomalies.agent-worker/codex-version-unavailable :anomalies.agent-worker/cli-missing))

      (not (or (:native/credential! native)
               (succeeded? (run-script! handle (shell/credential-script credentials)))))
      (conj :anomalies.agent-worker/credential-missing)

      (not (succeeded? (run-script! handle (shell/present-script shell/group-tool))))
      (conj :anomalies.agent-worker/cancel-tool-missing))))

(defn ^{:stratum 1} status
  "The turn's Status, or the failure: the status line exits nonzero only
   when it cannot tell (no `/proc`, a stat it cannot read, a scan that never
   settles, a group it cannot show to be the turn's), so that exit is
   returned with its stderr rather than read as an unknown state."
  [handle session]
  (let [[dir id] (shell/split-ref (:session/process-ref session))
        result (run-script! handle (shell/status-script dir id))]
    (cond
      (anomaly/anomaly? result) result
      (not= 0 (:exec/exit result))
      (anomaly/sub-anomaly :fault :anomalies.agent-worker/status-failed (msg/t :anomalies.agent-worker/status-failed)
                           (select-keys result [:exec/exit :exec/stderr]))
      :else (shell/status-of (:exec/stdout result)))))

(defn ^{:stratum 1} cancel! [handle session]
  (let [[dir id] (shell/split-ref (:session/process-ref session))]
    {:cancel/requested? (succeeded? (run-script! handle (shell/cancel-script dir id)))}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} launch!
  "Stage the turn's prompt (and settings), start the harness, and return its
   native references; a launch that printed no pid failed. A failure to
   stage the inputs started nothing; a failed launch command, whether the
   call failed, exited nonzero or printed no pid, may have, so it returns
   `:call/may-still-run?` and the caller records the turn as uncertain. A
   turn launches
   once: when an earlier launch recorded its pid (its reply may have been
   lost, or come back as a failure after the harness started), this returns
   that pid and writes and starts nothing, but only when that launch was for
   this `binding` and `text` (`turn-key`); otherwise another call holds the
   turn, and this one is refused as `turn-uncertain`. The same check applies
   when another launch claims the turn after that read but before this
   call's launch line runs. A recorded launch or key that cannot be read is
   marked `:call/may-still-run?` too, since that launch may be this call's.
   Inputs go to a
   staging directory of this call's own, so a call that loses the claim to
   a launch still in flight never rewrites the turn's inputs."
  [native handle config binding turn text native-id]
  (let [attempt (:worker/attempt binding)
        key (turn-key binding text)
        dir (shell/run-dir (:config/workdir config) attempt turn)
        staging (shell/turn-file dir (str "inputs-" (random-uuid)))
        recorded (recorded-launch handle config attempt turn)
        launched (when-not recorded
                   (anomaly/let-ok [_ (write-inputs! native handle staging text key)]
                     (let [script (shell/launch-script (:config/workdir config) dir staging
                                                       (command/argv native config dir native-id)
                                                       (when (:native/credential! native) governed/credential-env))
                           {:launch/keys [dispatched? result credential-id]} (launch-script! native handle staging script)
                           pid (cond-> (launched-pid result) dispatched? dispatched)]
                       (cond-> pid
                         (and credential-id (not (anomaly/anomaly? pid))) (assoc :launch/credential-id credential-id)))))
        found (or recorded (when (:launch/claimed? launched)
                             {:native/process-ref (shell/process-ref dir (:launch/pid launched))}))
        own (when (and found (not (anomaly/anomaly? found))) (own-launch native handle dir found key))]
    (cond
      (anomaly/anomaly? found) (dispatched found)
      (anomaly/anomaly? launched) launched
      (anomaly/anomaly? own) own
      own (assoc own :native/id native-id)
      :else (cond-> {:native/id native-id :native/process-ref (shell/process-ref dir (:launch/pid launched))}
              (:launch/credential-id launched) (assoc :native/credential-id (:launch/credential-id launched))))))

(defn ^{:stratum 2} recovered-launch
  "What a start or steer that may have launched `turn` launched: the
   recorded launch, carrying for a later turn the native session id the
   turn before it reported, which that steer resumed, so a recovered turn
   that ends before reporting its own id can still be steered. nil when
   nothing launched; `turn-uncertain` when the turn was launched for
   another call than `binding` and `text`, the text that call sent; an
   anomaly when any of these cannot be read."
  [native handle config binding turn text]
  (let [attempt (:worker/attempt binding)
        found (recorded-launch handle config attempt turn)
        own (when (and found (not (anomaly/anomaly? found)))
              (own-launch native handle (shell/run-dir (:config/workdir config) attempt turn) found (turn-key binding text)))
        prior (when (and own (not (anomaly/anomaly? own)) (< 1 turn))
                (read-dir native handle (shell/run-dir (:config/workdir config) attempt (dec turn))))]
    (cond
      (anomaly/anomaly? found) found
      (anomaly/anomaly? own) own
      (anomaly/anomaly? prior) prior
      prior (assoc own :native/id (:stream/native-id prior))
      :else own)))

(defn ^{:stratum 2} read-stream [native handle session]
  (read-dir native handle (first (shell/split-ref (:session/process-ref session)))))

(defn ^{:stratum 2} remaining-budget
  "The config the turn after `turns` runs under: its budget less the cost
   the attempt's earlier turns reported, since the harness counts only the
   run it is given. Unchanged without a budget; refused when an earlier
   turn's cost is unknown or unreadable, or nothing is left. The costs are
   summed with `+'`: the harness can rewrite earlier streams, and two valid
   integer costs can pass a long, which must read as spent, not throw."
  [native handle config attempt turns]
  (if-let [budget (:config/max-budget-usd config)]
    (let [reads (mapv #(read-dir native handle (shell/run-dir (:config/workdir config) attempt %)) (range 1 (inc turns)))
          usages (map #(if (anomaly/anomaly? %) % (:stream/usage %)) reads)
          costs (map :usage/cost-usd usages)
          spent (when (every? number? costs) (reduce +' costs))]
      (cond
        (some anomaly/anomaly? usages) (first (filter anomaly/anomaly? usages))
        (nil? spent) (refusal/reason-anomaly :anomalies.agent-worker/spend-unknown {})
        (<= budget spent) (refusal/reason-anomaly :anomalies.agent-worker/budget-exhausted {:usage/cost-usd spent})
        :else (assoc config :config/max-budget-usd (- budget spent))))
    config))
