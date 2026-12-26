;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.suite
  "The hosting-target suite as a qualification gate: one criterion for each
   check of each need, whether or not the target meets the need."
  (:require
   [ai.miniforge.hosting-target.local :as local]
   [ai.miniforge.hosting-target.messages :as msg]
   [ai.miniforge.hosting-target.needs :as needs]
   [ai.miniforge.hosting-target.target :as target]
   [ai.miniforge.resource-cleanup.interface :as resource-cleanup]
   [babashka.fs :as fs]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} own-directory
  "A new empty directory under `directory` for `need`'s adapter, removed
   with it when the run ends, so adapters cannot touch each other's files."
  [directory need]
  (fs/create-temp-dir {:dir directory :prefix (str (name (:need/id need)) "-")}))

(def ^{:stratum 0} statuses
  "A criterion's status and reason, by the fixture's outcome."
  {:check/passed {:criterion/status :status/pass}
   :check/failed {:criterion/status :status/fail :criterion/reason (msg/t :result/failed)}
   :check/unrun {:criterion/status :status/unrun :criterion/reason (msg/t :result/unrun)}})

(defn- ^{:stratum 0} criterion
  "The gate's criterion for one of `need`'s checks."
  [need check]
  (let [id (needs/criterion-id need check)
        description (msg/t (keyword "need" (name (:need/id need))))]
    {:criterion/id id :criterion/description description}))

(defn- ^{:stratum 0} failed-checks
  "A failed result for each of `checks`: opening the adapter threw `thrown`."
  [checks thrown]
  (let [detail {:thrown (target/class-name thrown)}]
    (for [check checks]
      {:check/id check :check/outcome :check/failed :check/detail detail})))

(defn- ^{:stratum 0} attempt
  "`[value nil]` when `f` returns, or `[nil thrown]` when it throws what a
   report can hold: an Exception, or a failed assertion, which is not one.
   An interrupt or any other Error is thrown on, also out of what it
   caused, or out of what kept it as suppressed."
  [f]
  ;; Plain try (dewey 211, exemption 1): this component has no slingshot
  ;; dependency, and the report wants the Throwable, which try+ unwraps
  ;; for an ex-info.
  (try
    [(f) nil]
    (catch Throwable thrown
      (let [fatal? #(or (instance? InterruptedException %) (and (instance? Error %) (not (instance? AssertionError %))))]
        (if-let [fatal (some (partial resource-cleanup/find-cause fatal?) (cons thrown (.getSuppressed thrown)))]
          (resource-cleanup/propagate! fatal)
          [nil thrown])))))

(defn- ^{:stratum 0} observed
  "What the report records beside a check: the adapter, whose it is, and
   what the check saw."
  [{adapter :adapter/name} detail]
  (let [owner (if (contains? local/adapters-namespaces (namespace adapter)) :owner/miniforge :owner/target)]
    {:adapter/name adapter :adapter/owner owner :check/detail detail}))

(defn- ^{:stratum 0} unrun
  "An unrun result for each of `need`'s checks: no adapter is named for it."
  [need]
  (let [why (msg/t :result/no-adapter)]
    (for [check (:need/checks need)
          :let [id (needs/criterion-id need check)]]
      {:criterion/id id :criterion/status :status/unrun :criterion/reason why})))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} gate
  "The gate that qualifies `target`, named for it."
  [target]
  (let [target-name (name (get-in target [:target/config :target/id]))
        id (keyword "hosting-target" target-name)
        title (msg/t :gate/title {:target target-name})
        criteria (vec (for [need needs/needs check (:need/checks need)] (criterion need check)))]
    {:gate/id id :gate/title title :gate/issue 2734 :gate/criteria criteria}))

(defn- ^{:stratum 1} outcomes
  "What `need`'s fixture found of `adapter`, opened in a directory of its
   own, one result per check. Its `:close!`, when it has one, is called
   after them. Every check fails when the adapter does not open, the
   fixture throws or the adapter does not close, and names the first."
  [{:need/keys [run checks] :as need} {:adapter/keys [open settings]} directory]
  (let [[{:keys [close!] :as opened} unopened] (attempt #(open settings (own-directory directory need)))
        [ran closed] (repeatedly #(volatile! nil))]
    (when-not unopened
      (resource-cleanup/finish! #(vreset! ran (attempt (partial run opened)))
                                #(vreset! closed (attempt (or close! (constantly nil))))))
    (let [[found unfinished] @ran
          [_ unclosed] @closed
          thrown (or unopened unfinished unclosed)]
      (if thrown (failed-checks checks thrown) found))))

(defn- ^{:stratum 1} criterion-result
  "The criterion result for `found`, one of `need`'s fixture results of
   `adapter`."
  [need adapter {:check/keys [id outcome detail]}]
  (let [criterion-id (needs/criterion-id need id)
        seen (observed adapter detail)]
    (assoc (get statuses outcome) :criterion/id criterion-id :criterion/observed seen)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} results
  "One criterion result for each of `need`'s checks, run on its adapter in
   `adapters`, which keeps its files under `directory`."
  [adapters directory need]
  (if-let [adapter (get adapters (:need/id need))]
    (map (partial criterion-result need adapter) (outcomes need adapter directory))
    (unrun need)))

;------------------------------------------------------------------------------ Rich Comment
(comment (gate {:target/config {:target/id :target/local}}))
