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
  "Whether a change re-routed a keyword its producer removed: the
   keyword is now written by a namespace the producer requires, and the
   change gave that namespace the keyword or gave the producer the
   require (`carries-route?`). The namespaces a file requires are read
   from its ns form (`required-names`); a namespace's keywords are those
   it writes in the code Clojure loads after the change, and those it
   names anywhere before (`carried-keywords`, `carrier-of-ns`)."
  (:require [ai.miniforge.gate.stale-references :as refs]
            [ai.miniforge.gate.stale-references.platform :as platform]
            [ai.miniforge.gate.stale-references.positions :as positions]
            [ai.miniforge.gate.stale-references.produced :as produced]
            [ai.miniforge.gate.stale-references.repo :as repo]
            [clojure.string :as str]
            [clojure.walk :as walk]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} ns-libspecs
  "[lib options] for each namespace an (ns ...) `form`'s :require and
   :use clauses load, read as clojure.core/load-libs reads them: a
   symbol, a vector whose second element is a keyword or absent, or each
   libspec of a prefix list or prefix vector under its prefix. `ns`
   quotes each clause, so `(quote a)` is a prefix list loading
   `quote.a`. A clause's keywords, :use or :reload among them, join each
   of its libspecs' options, as load-libs passes them."
  [form]
  (letfn [(expand [prefix spec]
            (let [lib #(cond->> (str %) prefix (str prefix "."))]
              (cond
                (symbol? spec) [[(lib spec) {}]]
                (and (vector? spec) (symbol? (first spec)) (or (nil? (second spec)) (keyword? (second spec))))
                [[(lib (first spec)) (into {} (map vec) (partition 2 (rest spec)))]]
                (and (sequential? spec) (symbol? (first spec)))
                (mapcat #(expand (lib (first spec)) %) (rest spec)))))]
    (for [clause (drop 2 form)
          :when (and (seq? clause) (contains? #{:require :use} (first clause)))
          :let [flags (zipmap (filter keyword? clause) (repeat true))]
          spec (rest clause)
          [lib opts] (expand nil spec)]
      [lib (merge opts flags)])))

(defn- ^{:stratum 0} libspec-aliases
  "[alias namespace] for each alias a libspec binds: Clojure binds both
   `:as` and `:as-alias` when a libspec gives both."
  [[lib {:keys [as as-alias]}]]
  (for [alias [as as-alias] :when alias]
    [alias (symbol lib)]))

(defn- ^{:stratum 0} loaded-lib
  "The namespace a libspec loads; nil for a lone `:as-alias`, which
   loads nothing unless used or reloaded."
  [[lib {:keys [as as-alias use reload reload-all]}]]
  (when (or as use reload reload-all (not as-alias))
    lib))

(defn- ^{:stratum 0} ns-form
  "The first (ns name ...) form among `forms` or a top-level `do`'s
   body, else nil: code such as `(set! *warn-on-reflection* true)` may
   precede it. Its second element is the namespace it declares."
  [forms]
  (let [head? (fn [sym form] (and (seq? form) (= sym (first form))))]
    (some #(when (and (head? 'ns %) (second %)) %)
          (mapcat #(tree-seq (partial head? 'do) rest %) forms))))

(defn- ^{:stratum 0} written-keywords
  "The keywords `form` writes, `data?` true when `form` is written: those
   `produced/form-keywords` finds, less the keys a fn destructures, which
   its callers write, and a `defmethod`'s dispatch value, which it reads."
  [data? form]
  (cond (keyword? form) (when data? [form])
        (and (seq? form) (= 'defmethod (positions/core-name (first form)))) (written-keywords data? (cons 'fn (drop 3 form)))
        :else (mapcat #(apply written-keywords %) (positions/children data? form))))

(defn- ^{:stratum 0} loaded-forms
  "What Clojure loads of `forms` (`platform/read-forms`): each reader
   conditional resolved to its `:clj` branch (`platform/platform-reads`),
   and each `(comment ...)` body, which never runs, dropped. A quoted
   form, or an ns form, whose clauses `ns` quotes, is data, kept whole."
  [forms]
  (letfn [(head? [heads form] (and (seq? form) (contains? heads (first form))))
          (strip [form]
            (cond (head? #{'quote 'ns} form) form
                  (head? #{'comment 'clojure.core/comment} form) nil
                  :else (walk/walk strip identity form)))]
    (keep strip (mapcat #(platform/platform-reads #{:clj} %) forms))))

(defn ^{:stratum 0} carries-route?
  "Whether this change routed `token` through `carrier` ({:ns :before
   :after}, keyword sets), a namespace the producer now requires: the
   carrier writes the token now and either named it nowhere before, by
   its namespace or through any alias (`base-names`), or was not among
   `required-before`, the namespaces the producer required before. A
   carrier that already had it on a require that already existed is
   coincidence. A nil `before` or `required-before`, unknown, gains or
   adds nothing."
  [token required-before {:keys [ns before after]}]
  (and (contains? after token)
       (or (and before (not-any? #(contains? before %) [token (str "::" (name (keyword (subs token 1))))]))
           (and required-before (not (contains? required-before ns))))))

(defn- ^{:stratum 0} base-names
  "Every keyword `content` names, as written and as each platform reads
   it (as `produced/names` reads them), nil when it cannot be read; an
   auto-resolved one as `::` and its name, whatever alias it is read in."
  [content]
  (when-let [forms (platform/read-forms (str content))]
    (into #{} (map #(if (str/starts-with? (str %) ":::") (str "::" (name %)) (str %)))
          (mapcat produced/named-keywords (concat forms (platform/platform-forms forms))))))

(defn- ^{:stratum 0} ns-source-paths
  "The non-test paths of `sources` that can declare `ns-name`."
  [sources ns-name]
  (let [stem (-> ns-name (str/replace "-" "_") (str/replace "." "/"))
        suffixes [(str stem ".clj") (str stem ".cljc")]]
    (->> sources
         (filter (fn [path] (some #(or (= path %) (str/ends-with? path (str "/" %))) suffixes)))
         (remove refs/test-path?))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} required-names
  "The namespaces `content`'s ns form loads in the code Clojure loads
   (`ns-libspecs`, `loaded-forms`, `loaded-lib`); nil, unknown, when
   `content` cannot be read or `ns-form` finds none. A require anywhere
   else -- discarded, commented, called at run time or quoted as data --
   routes nothing."
  [content]
  (when-let [decl (some-> (platform/read-forms (str content)) loaded-forms ns-form)]
    (into #{} (keep loaded-lib) (ns-libspecs decl))))

(defn- ^{:stratum 1} declared-ns
  "The namespace `content`'s ns form declares in the code Clojure loads,
   or nil."
  [content]
  (some-> (ns-form (loaded-forms (platform/read-forms (str content)))) second str))

(defn ^{:stratum 1} carried-keywords
  "The keywords `content` writes (`written-keywords`) in the code Clojure
   loads (`loaded-forms`), an auto-resolved one read through its ns form's
   name and aliases; nil when `content` cannot be read. Public for tests."
  [content]
  (let [decl (ns-form (loaded-forms (platform/read-forms (str content))))
        aliases (into {:current (second decl)} (mapcat libspec-aliases) (ns-libspecs decl))]
    (when-let [forms (platform/read-forms (str content) aliases)]
      (into #{} (comp (map str) (remove #(str/starts-with? % "::")))
            (mapcat (partial written-keywords false) (loaded-forms forms))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} carrier-of-ns
  "{:path :ns :before :after} for the one worktree source that can
   declare `ns-name`, when it does (`declared-ns`), else nil -- nil too
   when several can, since which one Clojure loads turns on the
   classpath. After is the keywords it writes; before, every one its
   base names (`base-names`), so no write the reading misses seems a
   gain. Before is nil, unknown, unless the base tree's one such source
   declares `ns-name`, read from wherever the base held it, so a carrier
   moved from .cljc to .clj gains nothing. A changed path's after is
   `after-of`'s (nil when deleted); an unchanged path's, its base's."
  [{:keys [worktree base changed after-of sources base-sources]} ns-name]
  (let [base-paths (ns-source-paths @base-sources ns-name)
        befores (zipmap base-paths (map #(repo/before-content worktree base %) base-paths))
        sole #(when (= 1 (count %)) (first %))
        declares? #(= ns-name (declared-ns %))
        before (sole (vals befores))
        [path after] (sole (keep #(when-let [after (if (contains? changed %) (get after-of %) (get befores %))]
                                    [% after])
                                 (ns-source-paths @sources ns-name)))]
    (when (declares? after)
      {:path path :ns ns-name
       :before (when (declares? before) (base-names before))
       :after (carried-keywords after)})))
