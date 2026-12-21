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
(ns ai.miniforge.phase-software-factory.implement-retry-integration-test
  "A network drop or backend timeout on every implement attempt, driven
   through the workflow runner: enter, the real curator, the real gates,
   leave and the FSM. The attempt at implement's default budget ends the
   run with the error's verdict, before the runner's consecutive-retry cap."
  (:require
   [clojure.java.io :as io]
   [clojure.test :refer [deftest testing is use-fixtures]]
   [ai.miniforge.agent.interface :as agent]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.phase.interface :as phase]
   [ai.miniforge.phase-software-factory.codex-pin :as codex-pin]
   [ai.miniforge.response.interface :as response]
   [ai.miniforge.workflow.interface :as workflow]
   [ai.miniforge.workflow.isolation-support :as iso]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} implement-only-workflow
  {:workflow/id :implement-retry-integration
   :workflow/version "1.0.0"
   :workflow/pipeline [{:phase :implement}]})

(def ^{:stratum 0} rename-input
  {:title "Rename" :description "Rename old-name" :intent "rename"})

(defn ^{:stratum 0} with-unconfigured-codex
  "Run `f` with no codex configured, whatever MINIFORGE_CODEX_PATH says."
  [f]
  (with-redefs [codex-pin/configured-codex-dir (constantly nil)]
    (f)))

(defn ^{:stratum 0} implement-budget
  "The implement phase's default `:budget :iterations`."
  []
  (get-in (phase/phase-defaults :implement) [:budget :iterations]))

(defn ^{:stratum 0} timeout-error
  "The implementer error for a timeout of `type`, its message as the llm
   client's `format-timeout-error` writes it."
  [type]
  (let [elapsed-ms 1000
        reason {:type type :message "no output" :elapsed-ms elapsed-ms}
        message (format "Adaptive timeout: no output (type: %s, elapsed: %dms)"
                        (name type) elapsed-ms)]
    (response/error message {:data {:timeout reason}})))

(defn ^{:stratum 0} write-nothing!
  [_worktree])

(defn ^{:stratum 0} rename-old-name!
  "Partial work: old-name renamed while src/app.clj still calls it, which
   the :stale-references gate denies."
  [worktree]
  (spit (io/file worktree "src/acme/core.clj") "(ns acme.core)\n\n(defn new-name [] 1)\n"))

(defn ^{:stratum 0} recording-turn
  "An implementer turn that records into `seen` the attempt number it was
   told, runs `write!` on the worktree, and answers `error`."
  [seen write! error]
  (fn [_implementer task ctx]
    (swap! seen conj (get-in task [:task/prior-attempts :attempt-number]))
    (write! (:execution/worktree-path ctx))
    error))

(defn ^{:stratum 0} run-opts
  "run-pipeline options for the repository at `repo`, with checkpoints
   and worktrees under `root`."
  [root repo]
  (let [event-stream (es/create-event-stream {:sinks [(es/durable-sink (constantly nil))]})
        executor (dag/create-worktree-executor (iso/worktree-config root))
        checkpoint-root (str root "/checkpoints")]
    {:event-stream event-stream
     :skip-lifecycle-events true
     :checkpoint/root checkpoint-root
     :executor executor
     :environment-id (random-uuid)
     :worktree-path repo}))

(defn ^{:stratum 0} init-repo!
  "A repository at `dir` whose acme.core/old-name is called from src/app.clj."
  [dir]
  (iso/init-host-repo! dir)
  (io/make-parents (io/file dir "src/acme/core.clj"))
  (spit (io/file dir "src/acme/core.clj") "(ns acme.core)\n\n(defn old-name [] 1)\n")
  (spit (io/file dir "src/app.clj")
        "(ns app\n  (:require [acme.core :as core]))\n\n(defn run [] (core/old-name))\n")
  (iso/git! (iso/launch-env) dir "add" "src")
  (iso/git! (iso/launch-env) dir "commit" "--quiet" "--no-verify" "-m" "acme")
  dir)

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} timeout-errors
  "The implementer's error for each timeout family and the verdict it ends
   the phase with."
  {:network-drop [(timeout-error :network-drop) :implement/network-dropped]
   :stream-idle [(timeout-error :stream-idle) :implement/backend-timeout]})

(def ^{:stratum 1} writes-by-disk
  {"no files" write-nothing!
   "partial files" rename-old-name!})

(defn ^{:stratum 1} run-implement!
  "Run `implement-only-workflow` on a fresh repository under `root`, every
   agent turn answering `error` after `write!` on the worktree. Returns
   [final-context attempt-numbers-the-agent-saw]."
  [root error write!]
  (let [seen (atom [])
        repo (init-repo! (str root "/repo"))]
    (with-redefs [agent/create-implementer (constantly {:type :mock-implementer})
                  agent/invoke (recording-turn seen write! error)]
      [(workflow/run-pipeline implement-only-workflow rename-input (run-opts root repo))
       @seen])))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} repeated-infra-timeouts-end-at-the-phase-budget-test
  (doseq [[type [error verdict]] timeout-errors
          [on-disk write!] writes-by-disk]
    (testing (str "given " type " on every attempt, " on-disk " on disk → " verdict)
      (let [root (iso/temp-root!)
            budget (implement-budget)
            attempt-numbers (into [nil] (range 2 (inc budget)))]
        (try
          (let [[ctx seen] (run-implement! root error write!)
                implement (get-in ctx [:execution/phase-results :implement])]
            (is (= attempt-numbers seen) "each retry is told which attempt it is")
            (is (= :failed (:execution/status ctx)))
            (is (= :failed (:status implement)))
            (is (= verdict (:verdict implement)))
            (is (response/error? (:result implement)) "nothing promoted")
            (is (not (get-in implement [:result :degraded-handoff?])))
            (is (not-any? #(= :phase-retries-exhausted (:type %)) (:execution/errors ctx))
                "the phase budget, not the runner's cap, ends the run")
            (when (= write! rename-old-name!)
              (is (= budget (count (:execution/gate-failure-history ctx)))
                  "the gates denied each attempt's partial work")))
          (finally
            (iso/delete-tree! root)))))))

;------------------------------------------------------------------------------ Fixtures
(use-fixtures :each with-unconfigured-codex)
