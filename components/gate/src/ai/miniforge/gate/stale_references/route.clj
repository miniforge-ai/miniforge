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
(ns ai.miniforge.gate.stale-references.route
  "Whether a change re-routed a keyword it removed from a producer: a
   namespace the producer now requires, its carrier, produces the keyword
   now, and the change gave the carrier the keyword or gave the producer
   the require. A carrier that already produced the keyword, on a require
   the producer already had, is coincidence: the trap-bench rename is one.
   A def'd name is never re-routed; its callers name the old namespace."
  (:require [ai.miniforge.gate.stale-references.platform :as platform]
            [ai.miniforge.gate.stale-references.produced :as produced]
            [ai.miniforge.gate.stale-references.repo :as repo]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} libspec-names
  "The namespaces SPEC, one argument of a `:require` clause, loads under
   PREFIX (nil at the top), as clojure.core/load-libs reads it: a symbol,
   or a vector whose second element is a keyword or absent, is a libspec;
   any other list or vector headed by a symbol is a prefix list, each
   later element a libspec under it."
  [prefix spec]
  (let [lib       #(cond->> (str %) prefix (str prefix "."))
        headed?   (and (sequential? spec) (symbol? (first spec)))
        libspec?  (and headed? (vector? spec) (or (nil? (second spec)) (keyword? (second spec))))]
    (cond
      (symbol? spec) [(lib spec)]
      libspec?       [(lib (first spec))]
      headed?        (mapcat #(libspec-names (lib (first spec)) %) (rest spec)))))

(defn ^{:stratum 0} carries-route?
  "Whether this change routed TOKEN through CARRIER ({:ns :before
   :after}, the keywords it produced before and produces now), a
   namespace the producer now requires: the carrier produces the token
   now and either gained it or was not among REQUIRED-BEFORE, the
   namespaces the producer required before. A nil :before, unreadable or
   absent, gained nothing."
  [token required-before {:keys [ns before after]}]
  (and (contains? after token)
       (or (and (some? before) (not (contains? before token)))
           (not (contains? required-before ns)))))

(defn ^{:stratum 0} carrier
  "The carrier of NS-NAME: its worktree source (`repo/ns-source` over
   ENV) with the keywords it produced before and produces now
   (`produced/loaded-keywords`), or nil when no worktree source declares
   it."
  [env ns-name]
  (when-let [{:keys [path before after]} (repo/ns-source env ns-name)]
    {:path   path
     :ns     ns-name
     :before (produced/loaded-keywords before)
     :after  (produced/loaded-keywords after)}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} required-names
  "The namespaces CONTENT's ns form requires, in the code Clojure on the
   JVM loads (`platform/clj-forms`): each libspec of its `:require`
   clauses (`libspec-names`). A require anywhere else (discarded,
   commented, called at run time or quoted as data) routes nothing, nor
   does any require in content edamame cannot read. Public for tests."
  [content]
  (let [form    (first (platform/clj-forms content))
        clauses (when (and (seq? form) (= 'ns (first form))) (drop 2 form))]
    (into #{}
          (for [clause clauses
                :when (and (seq? clause) (= :require (first clause)))
                spec (rest clause)
                lib (libspec-names nil spec)]
            lib))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} carrier-of
  "A function from a token removed from a producer, whose content was
   BEFORE and is AFTER, to the path of the carrier this change re-routed
   it through (`carries-route?`), or nil. The carriers are the sources of
   the namespaces AFTER requires (`carrier` over ENV), read once, on the
   first token asked about. They hold keywords only, so a def'd name is
   never re-routed."
  [env before after]
  (let [carriers        (delay (into [] (keep #(carrier env %)) (required-names after)))
        required-before (delay (required-names before))]
    (fn [token]
      (some #(when (carries-route? token @required-before %) (:path %)) @carriers))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; A prefix list's libspecs, under its prefix
  (libspec-names nil '(ai.m.c [report :as report] ledger))
  ;; => ("ai.m.c.report" "ai.m.c.ledger")

  ;; The namespaces an ns form requires
  (required-names "(ns x (:require [a.b :as b] (c [d :as d])))")
  ;; => #{"a.b" "c.d"}

  ;; A carrier that gained the token re-routes it, whatever the requires
  (carries-route? ":skipped" #{"a.b"} {:ns "a.b" :before #{} :after #{":skipped"}})
  ;; => true

  :leave-this-here)
