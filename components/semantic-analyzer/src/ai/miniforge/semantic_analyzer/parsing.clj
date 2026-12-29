;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0
(ns ai.miniforge.semantic-analyzer.parsing
  "Judge response parsing: the LLM's text into canonical violation maps.

   Everything here tolerates a model that answers badly — unparseable
   output and unplaceable rule tags are normalized, never thrown. An answer
   that is not a finding list parses to nil, never to an empty list, so a
   caller cannot mistake it for a clean file.

   Layer 0: code-fence stripping, keyword coercion, grades, by-rule
     indexing, single-form reading, failure message keys
   Layer 1: whole-response parsing, per-violation canonicalization
   Layer 2: canonicalization of a response and judge-failure violations"
  (:require
   [ai.miniforge.compliance-scanner.interface :as factory]
   [ai.miniforge.semantic-analyzer.messages :as messages]
   [clojure.edn :as edn]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} strip-code-fences
  "Remove markdown code fences from a string."
  [s]
  (cond-> s
    (str/starts-with? s "```") (str/replace #"^```\w*\n?" "")
    (str/ends-with? s "```")   (str/replace #"\n?```$" "")))

(def ^{:stratum 0} grades
  "The grades the judge gives a finding: :critical when the code is wrong or
   unsafe because of it, :major for a clear breach a reviewer would hold the
   change for, :minor for one worth noting but not worth holding it for."
  #{:critical :major :minor})

(defn ^{:stratum 0} ->model-kw
  "Coerce a keyword the model emits, its :rule-id or :grade (a keyword, or a
   \":std/foo\" or \"std/foo\" string), to a keyword; nil for anything else."
  [x]
  (cond
    (keyword? x) x
    (string? x)  (try
                   (-> x str/trim (str/replace #"^:" "") keyword)
                   (catch Exception _ nil))
    :else        nil))

(defn- ^{:stratum 0} read-single-form
  "The one EDN form `s` holds, or nil when it holds none or anything
   follows that form (a second form or trailing prose). `edn/read-string`
   reads only the first form, so a clean `[]` could hide findings after it."
  [s]
  (with-open [reader (java.io.PushbackReader. (java.io.StringReader. s))]
    (let [eof  (Object.)
          form (edn/read {:eof eof} reader)]
      (when (and (not (identical? eof form))
                 (identical? eof (edn/read {:eof eof} reader)))
        form))))

(def ^{:stratum 0} ^:private failure-message-keys
  "Message key for each way the judge can fail to give a judgement."
  {:call-failed       :judge/call-failed
   :unparseable       :judge/unparseable
   :deadline-exceeded :judge/deadline-exceeded
   :symlink           :judge/symlink
   :unreadable        :judge/unreadable})

(defn ^{:stratum 0} index-by-rule
  "Fold a flat seq of canonical violations onto `by-rule` as
   {rule-id [violation...]}."
  [by-rule violations]
  (reduce (fn [m v] (update m (:rule/id v) (fnil conj []) v)) by-rule violations))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} parse-judge-response
  "Parse the LLM's EDN response into violation maps.
   Returns a vector of violations (empty when the judge found none), or nil
   when the response is not an EDN vector of maps — the judge gave no
   judgement. A vector with any non-map entry (`[nil]`, `[:error]`, a
   string), or an answer with anything after its vector, is no judgement,
   not a clean file."
  [response-text]
  (try
    (let [cleaned (-> (str response-text) str/trim strip-code-fences str/trim)
          parsed  (read-single-form cleaned)]
      (when (and (vector? parsed) (every? map? parsed))
        parsed))
    (catch Exception _ nil)))

(defn ^{:stratum 1} raw->violation
  "Convert a single raw LLM violation to canonical shape via factory. The
   judge's :grade, when one of `grades` (see `->model-kw`), is kept under
   :semantic/grade; else there is none."
  [rule file-path v]
  (let [grade (grades (->model-kw (get v :grade)))]
    (cond-> (factory/->violation
             (get rule :rule/id)
             (get rule :rule/category "000")
             (get rule :rule/title)
             file-path
             (get v :line 0)
             (get v :current "")
             nil
             false
             (get v :message "Semantic analysis violation"))
      grade (assoc :semantic/grade grade))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} judge-failure-violation
  "A violation standing in for a judgement the judge did not give on
   `file-path`. `failure` is :call-failed, :unparseable,
   :deadline-exceeded, :symlink or :unreadable; `detail` fills the message. It blocks `rule` like a
   finding, so a judge outage never reads as compliance."
  [rule file-path failure detail]
  (assoc (raw->violation rule file-path
                         {:message (messages/t (get failure-message-keys failure)
                                               {:detail detail})})
         :semantic/judge-failure failure))

(defn ^{:stratum 2} judge-response->violations
  "Convert parsed judge response to canonical violation maps."
  [rule file-path raw-violations]
  (mapv #(raw->violation rule file-path %) raw-violations))
