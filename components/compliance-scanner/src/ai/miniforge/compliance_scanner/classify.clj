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
(ns ai.miniforge.compliance-scanner.classify
  "Classify violations: add :auto-fixable? and :rationale to each violation.

   Classification is pack-driven: uses :auto-fixable-default and
   :exclude-contexts metadata enriched onto violations during scan.
   Exclusion-context matching lives in `classify-exclusion` (rule 210: a
   fourth real layer here is the signal to split it).

   Layer 0: Remediation-strategy lookup, the non-mechanical strategy set,
            and the checks for a line patch that cannot change the file
   Layer 1: Single-violation classification
   Layer 2: Top-level classify-violations entry point"
  (:require [ai.miniforge.compliance-scanner.classify-exclusion :as exclusion]
            [ai.miniforge.compliance-scanner.messages :as msg]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private non-mechanical-strategies
  "Remediation strategies that are never applied mechanically, whatever a
   rule's `autoFixable` default says: `:semantic` needs an LLM judgement, and
   `:manual` declares a fix no machine can express."
  #{:semantic :manual})

(defn- ^{:stratum 0} remediation-strategy
  "Return the violation's declared remediation strategy, or nil when it declares
   none. `scan-pack-config/enrich-violation` supplies `:remediation-strategy`;
   the nested `[:remediation :strategy]` form is accepted for violations built
   directly rather than enriched from a pack rule."
  [violation]
  (get-in violation [:remediation :strategy]
          (get violation :remediation-strategy)))

(defn- ^{:stratum 0} line-replacement?
  "True when the patcher applies this violation by replacing `:current`
   with `:suggested` on its line. A `:prepend` or `:append` patch writes the
   `:remediation-template` instead and reads neither."
  [violation]
  (not (contains? #{:prepend :append} (get violation :remediation-type))))

(defn- ^{:stratum 0} spans-lines?
  "True when the violation's matched text crosses a line break, as a
   `:multiline?` rule's match can. The patcher replaces text within one line,
   so it cannot apply such a match."
  [violation]
  (str/includes? (str (get violation :current)) "\n"))

(defn- ^{:stratum 0} unchanged-suggestion?
  "True when the violation's suggestion equals its matched text, so applying
   it changes nothing. The suggestion is computed from the matched text
   alone; a pattern whose match depends on lookaround context finds no match
   there and returns the text unchanged. A nil suggestion is not checked."
  [violation]
  (let [suggested (get violation :suggested)]
    (and (some? suggested) (= suggested (get violation :current)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} classify-one
  "Classify a single violation using pack-enriched metadata.
   Uses :auto-fixable-default and :exclude-contexts from the pack rule.
   Violations declaring a non-mechanical remediation strategy (:semantic or
   :manual) are never auto-fixable — the declared strategy overrides the
   rule's :auto-fixable-default rather than being weighed against it. Nor is
   a line replacement whose match spans lines, which the line patcher
   cannot apply, or whose suggestion equals its match, which would change
   nothing. Prepend and append remediations are exempt from both: their
   template does not depend on the match."
  [violation]
  (let [auto-default (get violation :auto-fixable-default true)
        excludes     (get violation :exclude-contexts [])
        excluded?    (boolean (some #(exclusion/matches-exclude-context? violation %) excludes))
        strategy     (remediation-strategy violation)
        non-mech?    (contains? non-mechanical-strategies strategy)
        line?        (line-replacement? violation)
        spans?       (and line? (spans-lines? violation))
        unchanged?   (and line? (unchanged-suggestion? violation))]
    (assoc violation
           :auto-fixable? (and auto-default (not excluded?) (not non-mech?)
                               (not spans?) (not unchanged?))
           ;; `non-mech?` catches a strategy added to the set without its own branch.
           :rationale     (cond
                            (= :semantic strategy) (msg/t :classify/semantic-review)
                            non-mech?              (msg/t :classify/manual-strategy)
                            spans?                 (msg/t :classify/spans-lines)
                            unchanged?             (msg/t :classify/unchanged-suggestion)
                            excluded?              (msg/t :classify/json-context)
                            auto-default           (msg/t :classify/literal-default)
                            :else                  (str (get violation :rule/title "Manual review")
                                                        " — manual review required")))))

;------------------------------------------------------------------------------ Layer 2

;; Top-level entry point
(defn ^{:stratum 2} classify-violations
  "Add :auto-fixable? and :rationale to each violation.
   Returns updated violation list."
  [violations]
  (mapv classify-one violations))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (classify-violations
   [{:rule/id :std/clojure :rule/category "210"
     :file    "components/foo/src/ai/miniforge/foo/core.clj"
     :current "(get m :timeout 5000)"}
    {:rule/id :std/clojure :rule/category "210"
     :file    "server/handler.clj"
     :current "(get m :status :pending)"}
    {:rule/id :std/datever :rule/category "730"
     :file    "build.clj"
     :current "1.2.3"}
    {:rule/id :std/header-copyright :rule/category "810"
     :file    "docs/guide.md"
     :current "(missing copyright header)"}])

  :leave-this-here)
