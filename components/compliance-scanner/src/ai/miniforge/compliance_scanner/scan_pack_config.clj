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
(ns ai.miniforge.compliance-scanner.scan-pack-config
  "Pack-driven detection config conversion, split out of `scan` (rule 210:
   an eighth real layer there is the signal to split it). Converts
   compiled policy-pack rules into the detection config format `scan`
   dispatches on, and filters pack rules by the :rules selector. Rule/
   category selector matching lives in `scan-rule-selector`.

   File selection is NOT implemented here: `:file-pred` delegates to
   `policy-pack/path-in-scope?`, the single-path form of the scope test the
   workflow gate reaches through `filter-applicable-rules`. Two glob implementations
   would give a rule's declared `:exclude-globs` different meanings in the
   gate and in a scan — `**/*.sh` covers a root-level `build.sh` under
   policy-pack's matcher and not under java.nio's.

   Layer 0: first-match replacement, scannable-types, violation enrichment
   Layer 1: suggest-fn building, pack-rule filtering by the :rules option
   Layer 2: detection config conversion"
  (:require [ai.miniforge.compliance-scanner.scan-rule-selector :as rule-selector]
            [ai.miniforge.policy-pack.interface :as policy-pack]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

;; Pack-driven detection config
(defn- ^{:stratum 0} first-match-replacement
  "The replacement for the first match of `pat` in `text`, with $1/$2/$3
   group references expanded, or nil when `text` is nil or has no match.
   `replace-first` rewrites that same match, so the replacement is what lies
   between the unchanged head and tail."
  [pat replacement text]
  (let [^java.util.regex.Matcher m (some->> text (re-matcher pat))]
    (when (and m (.find m))
      (let [replaced (str/replace-first text pat replacement)
            tail     (- (count text) (.end m))]
        (subs replaced (.start m) (- (count replaced) tail))))))

(def ^{:stratum 0} ^:private scannable-types
  "Detection types the compliance scanner can process."
  #{:content-scan :diff-analysis :plan-output})

(defn ^{:stratum 0} enrich-violation
  "Attach remediation metadata from the pack rule to a violation map.
   Downstream classify and execute phases use these fields. `classify` reads
   `:remediation-strategy` to refuse a `:semantic` or `:manual` rule."
  [violation remediation]
  (cond-> violation
    (get remediation :strategy)
    (assoc :remediation-strategy (get remediation :strategy))

    (get remediation :type)
    (assoc :remediation-type (get remediation :type))

    (get remediation :template)
    (assoc :remediation-template (get remediation :template))

    (some? (get remediation :auto-fixable-default))
    (assoc :auto-fixable-default (get remediation :auto-fixable-default))

    (get remediation :exclude-contexts)
    (assoc :exclude-contexts (get remediation :exclude-contexts))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} build-suggest-fn
  "Build a suggest function from pack detection and remediation config.
   The function takes the text the rule was matched against: the line, or the
   whole file for a `:multiline?` rule. It returns `first-match-replacement`
   for that text. Run on the matched text alone, a lookaround or an
   alternation can match differently and yield a wrong replacement. Without
   a `:replacement` it suggests nothing."
  [detection remediation]
  (if-let [replacement (get remediation :replacement)]
    (partial first-match-replacement (re-pattern (get detection :pattern)) replacement)
    (constantly nil)))

(defn ^{:stratum 1} filter-pack-rules
  "Filter compiled pack rules by the :rules option.

   Supported selectors:
   - :all / :always-apply — all rules with scannable detection types
   - keyword — single rule ID match
   - set of keywords — matches rule IDs OR category IDs
     e.g. #{:std/clojure :mf.cat/workflows}

   Only rules with scannable detection types (content-scan, diff-analysis,
   plan-output) pass through."
  [pack-rules opts]
  (let [raw       (get opts :rules :always-apply)
        requested (if (string? raw)
                    (let [trimmed (cond-> raw (str/starts-with? raw ":") (subs 1))]
                      (if (str/blank? trimmed) :always-apply (keyword trimmed)))
                    raw)
        scannable (filter #(contains? scannable-types
                                      (get-in % [:rule/detection :type]))
                          pack-rules)]
    (cond
      (contains? #{:all :always-apply} requested) scannable
      (keyword? requested)  (filter #(= requested (:rule/id %)) scannable)
      (set? requested)      (filter (fn [rule]
                                      (some #(rule-selector/rule-matches-selector? rule %) requested))
                                    scannable)
      :else                 scannable)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} pack-rule->detection-config
  "Convert a compiled pack rule into the detection config format used by scan-file.
   Returns nil for rules without :content-scan detection.

   Returns the rule's `policy-pack/scope-glob-anomaly` in place of a config
   when one of its `:file-globs` or `:exclude-globs` does not compile. Such an
   exclusion matches nothing, so the rule is refused rather than run on, and
   auto-fixed in, the files it excludes. `scan` reports it under
   `:rules-refused`."
  [rule]
  (let [detection   (get rule :rule/detection)
        remediation (get rule :rule/remediation)
        applies-to  (get rule :rule/applies-to)]
    (when (= :content-scan (get detection :type))
      (or (policy-pack/scope-glob-anomaly rule)
          (cond->
            {:rule/id       (get rule :rule/id)
             :rule/category (get rule :rule/category)
             :title         (get rule :rule/title)
             :pattern       (re-pattern (get detection :pattern))
             :file-pred     #(policy-pack/path-in-scope? applies-to %)
             :suggest-fn    (build-suggest-fn detection remediation)
             :detect-mode   (get detection :mode :positive)}

            (get detection :email-pattern)
            (assoc :email-pattern (re-pattern (get detection :email-pattern)))

            (true? (get detection :multiline?))
            (assoc :multiline? true)

            remediation
            (assoc :remediation remediation))))))
