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
(ns ai.miniforge.cli.main.commands.scan.options
  "Pack, repo-config and rule-selector resolution for the scan command,
   split out of `commands.scan` (rule 210: that namespace measured 6
   layers, max 3). Nothing here prints; a file that does not parse, a
   pack that cannot be found, or a `--standards` path that is not a
   directory, comes back as an anomaly for the command to report.

   Layer 0: EDN reading, the pack shape check, the rules selector, the
            `--standards` check, the name of a pack with no rules, the
            rule-source refusals and their text
   Layer 1: one pack by name or path, the repo config
   Layer 2: the packs a repo config declares, the `--pack` check"
  (:require
   [babashka.fs :as fs]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.cli.messages :as messages]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private repo-config-path ".miniforge/config.edn")

(defn- ^{:stratum 0} safe-read-edn
  "Read and parse an EDN string. Returns the parsed value on success,
   or a canonical `:invalid-input` anomaly (subtype `:anomalies.scan/edn-parse-error`)
   on failure; does not print diagnostics. Source label is stored under
   `:anomaly/data :source`."
  [source-label content]
  (try
    (edn/read-string content)
    (catch Exception e
      (anomaly/sub-anomaly :invalid-input :anomalies.scan/edn-parse-error
                           (ex-message e)
                           {:source source-label}))))

(defn- ^{:stratum 0} pack-or-refusal
  "`value`, read from pack `pack-ref`, when it is an anomaly or a map whose
   `:pack/rules` is a sequential collection, which may be empty. Anything
   else, such as nil, false, a vector, a string or a map without rules, is
   the `:invalid-input` anomaly (subtype `:anomalies.scan/pack-invalid`):
   read as no pack it would have the standards scanned in its place."
  [pack-ref value]
  (if (or (anomaly/anomaly? value)
          (and (map? value) (sequential? (get value :pack/rules))))
    value
    (anomaly/sub-anomaly :invalid-input :anomalies.scan/pack-invalid
                         (messages/t :scan/pack-invalid {:pack pack-ref})
                         {:pack pack-ref})))

(defn ^{:stratum 0} resolve-rules-selector
  "Parse the --rules option into a selector value."
  [rules-opt]
  (cond
    (nil? rules-opt)           :all
    (= "all" rules-opt)        :all
    (= "always-apply" rules-opt) :always-apply
    :else                      (keyword rules-opt)))

(defn ^{:stratum 0} standards-refusal
  "An `:invalid-input` anomaly (subtype `:anomalies.scan/standards-not-found`)
   naming the path when `opts` names a `:standards` path that is not a
   directory: the user asked for rules that would never run. Nil when the
   path is a directory or `opts` names none, so a missing default stays
   silent."
  [opts]
  (let [path (get opts :standards)]
    (when (and (some? path) (not (fs/directory? path)))
      (anomaly/sub-anomaly :invalid-input :anomalies.scan/standards-not-found
                           (messages/t :scan/standards-not-found {:path path})
                           {:standards path}))))

(defn ^{:stratum 0} empty-pack-name
  "The name to report for `pack`, the pack a scan will run, when it has no
   rules: its :pack/id, else the `--pack` in `opts`, else the packs
   `repo-config` lists. Nil when there is no pack or it has rules. Such a
   pack is the rule source, so the scan runs no policy rule, and the user
   is told rather than shown a clean result."
  [opts repo-config pack]
  (when (and pack (empty? (get pack :pack/rules)))
    (or (get pack :pack/id)
        (get opts :pack)
        (str/join ", " (get repo-config :repo/packs)))))

(def ^{:stratum 0} ^:private source-refusal-subtypes
  #{:anomalies.scan/standards-not-found :anomalies.scan/pack-not-found
    :anomalies.scan/pack-invalid :anomalies.scan/edn-parse-error})

(defn ^{:stratum 0} refusal-message
  "The line to print for `refusal`, a rule-source anomaly from this
   namespace: its message, with the file named for a pack that does not
   parse, whose message is the reader's alone."
  [refusal]
  (if (= :anomalies.scan/edn-parse-error (get refusal :anomaly/subtype))
    (messages/t :scan/edn-parse-error {:source  (get-in refusal [:anomaly/data :source])
                                       :message (get refusal :anomaly/message)})
    (get refusal :anomaly/message)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} source-refusal?
  "True when `x` is the anomaly this namespace returns for a rule source
   that cannot be used: a `--standards` path that is not a directory, or a
   pack that cannot be found, is not a pack, or does not parse."
  [x]
  (contains? source-refusal-subtypes (get x :anomaly/subtype)))

(defn ^{:stratum 1} resolve-pack
  "Resolve a pack by name or path. Returns the loaded pack map, a
   `:not-found` anomaly (subtype `:anomalies.scan/pack-not-found`) when no
   file and no bundled pack has that name, a canonical `:invalid-input`
   anomaly (subtype `:anomalies.scan/edn-parse-error`) when the file exists
   but is malformed, or the `:anomalies.scan/pack-invalid` anomaly when it
   parses to something other than a pack (`pack-or-refusal`). A pack that
   cannot be used is not skipped: none of the rules asked for would run."
  [pack-ref]
  (cond
    (fs/exists? pack-ref)
    (pack-or-refusal pack-ref (safe-read-edn (str pack-ref) (slurp (str pack-ref))))

    :else
    (let [resource-path (str "policy_pack/packs/" pack-ref ".pack.edn")]
      (if-let [url (io/resource resource-path)]
        (pack-or-refusal pack-ref (safe-read-edn resource-path (slurp url)))
        (anomaly/sub-anomaly :not-found :anomalies.scan/pack-not-found
                             (messages/t :scan/pack-not-found {:pack pack-ref})
                             {:pack pack-ref})))))

(defn ^{:stratum 1} load-repo-config
  "Load .miniforge/config.edn from the repo root. Returns nil if absent,
   or a canonical `:invalid-input` anomaly (subtype `:anomalies.scan/edn-parse-error`)
   if the file exists but is malformed."
  [repo-path]
  (let [path (fs/path repo-path repo-config-path)]
    (when (fs/exists? path)
      (safe-read-edn (str path) (slurp (str path))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} resolve-packs-from-config
  "Load all packs declared in :repo/packs.
   Returns the merged pack map, nil when no pack is declared, or the first
   anomaly of a declared pack that cannot be found, does not parse, or is
   not a pack. The
   merged pack is kept when it has no rules: the packs the repo chose are
   the rule source, and the standards directory is not scanned in their
   place."
  [repo-config]
  (let [pack-names (get repo-config :repo/packs [])]
    (when (seq pack-names)
      (let [results (mapv resolve-pack pack-names)]
        (or (some #(when (anomaly/anomaly? %) %) results)
            {:pack/rules (vec (mapcat :pack/rules results))})))))

(defn ^{:stratum 2} pack-refusal
  "The anomaly when `opts` names a `:pack` that no file and no bundled pack
   has, or that is not a pack (`pack-or-refusal`), so none of its rules
   could run; nil otherwise. A pack file that does not parse is not
   reported here: the command fails on it when it loads the pack."
  [opts]
  (when-let [pack-ref (get opts :pack)]
    (let [pack (resolve-pack pack-ref)]
      (when (#{:anomalies.scan/pack-not-found :anomalies.scan/pack-invalid}
             (:anomaly/subtype pack))
        pack))))
