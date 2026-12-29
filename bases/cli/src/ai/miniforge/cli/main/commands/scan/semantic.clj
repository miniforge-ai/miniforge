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
(ns ai.miniforge.cli.main.commands.scan.semantic
  "The scan command's semantic pass: behavioral rules judged by an LLM,
   split out of `commands.scan` (rule 210: that namespace measured 6
   layers, max 3).

   Layer 0: per-rule result printing, sorting rules by the files they
            select, a judged rule's refusal, the refusal of a rule or a
            pass not judged, the bundled pack, the unavailable notice
   Layer 1: judging the runnable rules
   Layer 2: the pass over every behavioral rule"
  (:require
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.cli.main.display :as display]
   [ai.miniforge.cli.main.util :as util]
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.policy-pack.interface :as policy-pack]
   [ai.miniforge.semantic-analyzer.interface :as semantic]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} print-rule-result
  "Print a judged rule's findings line."
  [result]
  (display/print-info
   (messages/t :scan/rule-findings
               {:rule        (name (get result :rule/id :unknown))
                :count       (count (:violations result))
                :files       (:files-analyzed result)
                :duration-ms (:duration-ms result)})))

(defn- ^{:stratum 0} sort-rule
  "`sorted` with `rule` added by what `select-files-for-rule` finds for it
   under `repo-path`. An anomaly, as when git cannot list the tracked files,
   goes under `:refused` with the rule's id added to its data: the rule
   cannot be judged, so the scan is incomplete. A rule that selects a file
   goes under `:runnable`. One that selects none, as a rule for another
   language, is left out."
  [repo-path sorted rule]
  (let [selection (semantic/select-files-for-rule repo-path rule)]
    (cond
      (anomaly/anomaly? selection)
      (update sorted :refused conj (assoc-in selection [:anomaly/data :rule/id] (:rule/id rule)))
      (seq selection) (update sorted :runnable conj rule)
      :else sorted)))

(defn- ^{:stratum 0} judged-refusal
  "The refusal for a rule the judge did not complete, nil for one it did. A
   rule whose own file selection failed, as when git could not list the
   tracked files after `sort-rule` had, gets the anomaly `analyze-rule`
   returned under `:anomaly`. A rule that timed out gets a `:timeout`
   anomaly, and one that failed otherwise an `:unavailable` anomaly giving
   its error. Each carries the rule's id, so a scan whose judge could not
   judge a rule is incomplete, not clean."
  [{:keys [status] :as result}]
  (let [rule-id (:rule/id result)]
    (cond
      (= :completed status) nil
      (:anomaly result)     (assoc-in (:anomaly result) [:anomaly/data :rule/id] rule-id)
      (= :timeout status)   (anomaly/anomaly :timeout (messages/t :scan/judge-timeout)
                                             {:rule/id rule-id :status status})
      :else                 (anomaly/anomaly :unavailable
                                             (messages/t :scan/judge-failed
                                                         {:message (get result :error (name (or status :unknown)))})
                                             {:rule/id rule-id :status status}))))

(defn- ^{:stratum 0} not-judged
  "The result for `rule` when judging threw `message` before any result
   came back: an `:error` result, which `judged-refusal` refuses."
  [message rule]
  {:rule/id (:rule/id rule) :violations [] :status :error :error message})

(defn- ^{:stratum 0} pass-refusal
  "The refusal when the pass could not load or select its rules, so it
   judged none, with the cause's `message`."
  [message]
  (anomaly/anomaly :unavailable (messages/t :scan/semantic-not-run {:message message})
                   {:rule/id :semantic-pass}))

(defn- ^{:stratum 0} bundled-pack
  "The bundled standards pack, judged when the standards do not compile, or
   nil when it is not on the classpath."
  []
  (when-let [url (io/resource "packs/miniforge-standards.pack.edn")]
    (edn/read-string (slurp url))))

(defn- ^{:stratum 0} print-unavailable!
  "Print that semantic analysis is unavailable, giving `message`."
  [message]
  (display/print-info (messages/t :scan/semantic-unavailable {:message message})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} judged
  "Each rule in `rules` judged under `repo-path`, its result printed unless
   it is a refusal, which the scan reports with the others; [] when there is
   no rule. When judging throws, as when no LLM client is configured, it
   prints that semantic analysis is unavailable and returns a `not-judged`
   result per rule, so each is refused and the scan is incomplete."
  [repo-path rules]
  (if (seq rules)
    (try+
      (let [client  (llm/create-client)
            _       (display/print-info (messages/t :scan/semantic-analyzing {:count (count rules)}))
            results (semantic/analyze-rules-parallel client llm/complete repo-path rules
                                                     {:timeout-ms 120000 :max-parallel 4})]
        (doseq [result results :when (nil? (judged-refusal result))]
          (print-rule-result result))
        results)
      (catch InterruptedException interrupted
        (.interrupt (Thread/currentThread))
        (throw interrupted))
      (catch Error fatal (throw fatal))
      (catch Object failure
        (let [message (util/caught-message failure (:throwable &throw-context))]
          (print-unavailable! message)
          (mapv (partial not-judged message) rules))))
    []))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-semantic-analysis
  "Run LLM-based semantic analysis on behavioral rules in parallel.
   Only runs rules that have matching files in the repo.

   Returns `{:violations [...] :rules-refused [...]}`. `:rules-refused`
   holds the compile refusal of each standards file that did not compile,
   or of the standards directory when it did not compile as a whole: the
   pass has no rule for those, so it cannot judge them. It also holds the
   refusal of each rule whose files could not be selected, as when git
   cannot list the tracked files, before judging or during it, and of each
   rule the judge did not complete (`judged-refusal`), so such a scan is
   incomplete rather than clean. When the standards do not compile it
   judges the bundled pack's rules. Returns nil when neither loads and
   nothing was refused. When judging throws it prints that semantic
   analysis is unavailable and refuses every rule it would have judged.
   When loading the pack or selecting the files throws it prints the same
   and returns the standards' refusals with the `pass-refusal`."
  [repo-path standards-path]
  (let [compiled (policy-pack/compile-standards-pack standards-path)
        refused  (policy-pack/standards-refusals compiled)]
    (try
      (if-let [pack (if (:success? compiled) (:pack compiled) (bundled-pack))]
        (let [all-rules   (semantic/behavioral-rules (:pack/rules pack))
              {rules :runnable unlisted :refused}
              (reduce (partial sort-rule repo-path) {:runnable [] :refused []} all-rules)
              skipped     (- (count all-rules) (count rules) (count unlisted))]
          (when (pos? skipped)
            (display/print-info (messages/t :scan/semantic-skipped {:count skipped})))
          (let [results (judged repo-path rules)]
            {:rules-refused (-> (vec refused) (into unlisted) (into (keep judged-refusal) results))
             :violations    (vec (mapcat :violations results))}))
        (when (seq refused) {:violations [] :rules-refused refused}))
      (catch Exception e
        (print-unavailable! (.getMessage e))
        {:violations [] :rules-refused (conj (vec refused) (pass-refusal (.getMessage e)))}))))
