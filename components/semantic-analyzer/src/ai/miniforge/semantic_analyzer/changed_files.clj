;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0
(ns ai.miniforge.semantic-analyzer.changed-files
  "The changed-files analysis scope: judge an explicit set of {:path :content}
   entries instead of scanning the repo. A run gates only the files it
   touched, and an in-scope file is judged in full.

   Two shapes: one rule across the changed files (`analyze-rule-on-files`),
   and the batched form of one call per file across many rules
   (`analyze-rules-on-files`).

   Layer 0: one rule over the changed files; the rules that apply to one
     file; deadline failures for a file; one judge call within the budget
   Layer 1: the batched per-file fold across all rules (over Layer 0)"
  (:require
   [ai.miniforge.policy-pack.interface :as policy-pack]
   [ai.miniforge.semantic-analyzer.judge :as judge]
   [ai.miniforge.semantic-analyzer.limits :as limits]
   [ai.miniforge.semantic-analyzer.parsing :as parsing]
   [ai.miniforge.semantic-analyzer.selection :as selection]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} analyze-rule-on-files
  "Analyze an explicit set of changed files against one rule, instead of
   scanning the whole repo. `files` is a vector of {:path :content}. Filters to
   files in the rule's path scope and under the size limit, runs the judge per
   file, and returns the same result shape as `core/analyze-rule`.

   This is the changed-files scope: a run gates only the files it touched, and
   an in-scope file is judged in full (every violation in it must be fixed).

   A rule whose `:file-globs` or `:exclude-globs` does not compile judges no
   file and returns `:status :error` naming the pattern, as `analyze-rule`
   does."
  [llm-client complete-fn rule files]
  (let [start-ms (System/currentTimeMillis)
        refused  (policy-pack/scope-glob-anomaly rule)
        eligible (if refused
                   []
                   (vec (->> files
                             (filter (fn [{:keys [path content]}]
                                       (and (string? path) (string? content)
                                            (selection/file-under-size-limit? content)
                                            (selection/in-rule-scope? rule path))))
                             (take limits/max-files-per-rule))))
        viols    (vec (mapcat (fn [{:keys [path content]}]
                                (judge/analyze-file llm-client complete-fn rule path content))
                              eligible))
        end-ms   (System/currentTimeMillis)]
    (cond-> {:rule/id        (get rule :rule/id)
             :violations     viols
             :files-analyzed (count eligible)
             :duration-ms    (- end-ms start-ms)
             :status         :completed}
      refused (assoc :status :error :error (get refused :anomaly/message)))))

(defn- ^{:stratum 0} applicable-rules
  "The rules whose path scope covers ONE changed file, or nil when the file is
   skipped — bad shape, or no rule applies — so no LLM call is spent on it."
  [rules {:keys [path] :as file}]
  (when (selection/judgeable-file? file)
    (not-empty (filterv #(selection/in-rule-scope? % path) rules))))

(defn- ^{:stratum 0} deadline-violations
  "Judge failures for a file reached after the deadline: one per applicable
   rule, so the unjudged file blocks instead of being skipped."
  [applicable path deadline-ms]
  (mapv #(parsing/judge-failure-violation % path :deadline-exceeded deadline-ms)
        applicable))

(defn- ^{:stratum 0} call-failed-violations
  "Judge failures for a file whose judge call threw: one per rule it asked
   about, as a call answering `:success false` gives."
  [rules path detail]
  (mapv #(parsing/judge-failure-violation % path :call-failed detail) rules))

(defn- ^{:stratum 0} judge-within
  "(judge-fn) bounded by `remaining-ms`: its result, ::deadline when the
   call is still running then, after cancelling it, or {::failed message}
   when judge-fn throws an exception, such as a backend that cannot start.
   An Error or an InterruptedException judge-fn throws is rethrown as
   itself, so an interrupted backend stops the batch; an interrupt of the
   waiting thread cancels the call and is rethrown."
  [remaining-ms judge-fn]
  (let [call (future (judge-fn))]
    (try+
      (let [result (deref call (max 0 remaining-ms) ::deadline)]
        (when (= ::deadline result) (future-cancel call))
        result)
      (catch InterruptedException e
        (future-cancel call)
        (throw e))
      (catch Object _
       ;; deref wraps what judge-fn threw in an ExecutionException, and try+
       ;; shows an ex-info inside one as its data: read the cause off it.
        (let [thrown (:throwable &throw-context)
              cause  (when (instance? java.util.concurrent.ExecutionException thrown)
                       (.getCause ^Throwable thrown))]
          (if (and (instance? Exception cause) (not (instance? InterruptedException cause)))
            {::failed (or (ex-message cause) (.getName (class cause)))}
            (throw (or cause thrown))))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} analyze-rules-on-files
  "Batched changed-files judge: ONE LLM call per file, covering all `rules` whose
   globs match that file (and that are under the size limit). `files` is a vector
   of {:path :content}, `rules` a vector of rule maps. Returns
   {:by-rule {rule-id [violation...]} :files-analyzed int :calls int
    :duration-ms int :status :completed|:deadline-exceeded}.

   This collapses the per-rule-per-file judge (analyze-rule-on-files run once per
   rule) into one call per file: the rule pack is sent once per file, not once
   per (rule, file).

   Bounded by `:deadline-ms` (default `limits/judge-deadline-ms`): each judge
   call runs within what is left of it, and a call still running when it
   passes is cancelled. That file and every file still unjudged get
   judge-failure violations for their applicable rules, and the status is
   :deadline-exceeded. Nothing is skipped.

   `:verdicts` is an atom the judge's answers are kept in, for a caller that
   judges the same files more than once. A rule it has an answer for on a
   file's path and content keeps that answer, even past the deadline, and the
   call asks about the file's other rules. With none left there is no call,
   and `:calls` counts only the calls made. An answer is kept only once this
   loop has it: a call cancelled at the deadline keeps nothing, even if it
   answers later. A call answering after another call sharing the atom kept
   a verdict on the same file and rule reports the kept verdict, and so does
   a call that fails, throws or is cut off at the deadline. A call whose
   judge throws an exception is a failed call: a `:call-failed` failure for
   each rule it asked about. An interrupted judge stops the batch.

   Every rule's globs must compile: an exclusion that does not compile
   excludes nothing. The gate's judge, the production caller, holds only
   rules from packs `policy-pack/compile-pack-checks` accepted, and that
   refuses a pack with such a rule before any judge call."
  ([llm-client complete-fn rules files]
   (analyze-rules-on-files llm-client complete-fn rules files {}))
  ([llm-client complete-fn rules files {:keys [deadline-ms verdicts]
                                        :or   {deadline-ms limits/judge-deadline-ms}}]
   (let [start-ms (System/currentTimeMillis)]
     (loop [fs (seq files), by-rule {}, analyzed 0, calls 0, late? false]
       (if-let [{:keys [path content] :as file} (first fs)]
         (let [applicable (applicable-rules rules file)
               kept       (judge/kept-verdicts verdicts applicable path content)
               by-rule    (parsing/index-by-rule by-rule (mapcat kept applicable))
               unjudged   (not-empty (filterv (complement kept) applicable))
               now-late?  (or late?
                              (>= (- (System/currentTimeMillis) start-ms) deadline-ms))]
           (cond
             ;; skipped (bad shape or no applicable rule) — no call spent
             (nil? applicable) (recur (next fs) by-rule analyzed calls now-late?)
             ;; every rule has a kept verdict — no call spent
             (nil? unjudged)   (recur (next fs) by-rule (inc analyzed) calls late?)
             ;; past the deadline — fail closed on this file, no call spent
             now-late?         (recur (next fs)
                                      (parsing/index-by-rule
                                       by-rule (deadline-violations unjudged path deadline-ms))
                                      analyzed calls true)
             :else
             (let [remaining (- deadline-ms (- (System/currentTimeMillis) start-ms))
                   judged    (judge-within remaining
                                           #(judge/analyze-file-batched
                                             llm-client complete-fn unjudged path content))
                   answer    (if-let [detail (::failed judged)]
                               (call-failed-violations unjudged path detail)
                               judged)]
               (if (= ::deadline judged)
                 ;; the call outlasted the deadline — fail closed on this file,
                 ;; but for a rule another call kept a verdict on meanwhile
                 (recur (next fs)
                        (parsing/index-by-rule
                         by-rule (judge/kept-or verdicts unjudged path content
                                                (deadline-violations unjudged path deadline-ms)))
                        analyzed (inc calls) true)
                 ;; judged, or failed — one call made; keep it and fold what is kept (possibly none)
                 (recur (next fs)
                        (parsing/index-by-rule
                         by-rule (judge/keep-verdicts! verdicts unjudged path content answer))
                        (inc analyzed) (inc calls) false)))))
         {:by-rule        by-rule
          :files-analyzed analyzed
          :calls          calls
          :duration-ms    (- (System/currentTimeMillis) start-ms)
          :status         (if late? :deadline-exceeded :completed)})))))
