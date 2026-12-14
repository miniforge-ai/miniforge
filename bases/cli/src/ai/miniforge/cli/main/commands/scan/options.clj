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
   layers, max 3). Nothing here prints; a file that cannot be read or
   does not parse, a pack that cannot be found, or a `--standards` path
   that is not a directory, comes back as an anomaly for the command to
   report.

   Layer 0: file and EDN reading, the pack shape check, the rules
            selector, the `--standards` check, the name of a pack with no
            rules, the text of a rule-source refusal, a bundled pack's URL
   Layer 1: one pack by name or path, the file it is read from, the repo
            config, the check of the standards directory a scan with no
            pack compiles
   Layer 2: the packs a repo config declares, the `--pack` check"
  (:require
   [babashka.fs :as fs]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.policy-pack.interface :as policy-pack]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private repo-config-path ".miniforge/config.edn")

(defn- ^{:stratum 0} read-source
  "The text of `source`, a file path or resource URL, or the `:invalid-input`
   anomaly (subtype `:anomalies.scan/file-unreadable`) naming `source-label`
   when it cannot be read, such as a directory or a file without read
   permission."
  [source-label source]
  (try+
    (slurp source)
    (catch java.io.IOException e
      (anomaly/sub-anomaly :invalid-input :anomalies.scan/file-unreadable
                           (messages/t :scan/file-unreadable {:source source-label
                                                              :error  (ex-message e)})
                           {:source source-label}))))

(defn- ^{:stratum 0} safe-read-edn
  "Parse `content`, an EDN string. Returns the parsed value on success,
   or a canonical `:invalid-input` anomaly (subtype `:anomalies.scan/edn-parse-error`)
   on failure; does not print diagnostics. Source label is stored under
   `:anomaly/data :source`. An anomaly from `read-source` in place of
   `content` is returned as is."
  [source-label content]
  (if (anomaly/anomaly? content)
    content
    (try
      (edn/read-string content)
      (catch Exception e
        (anomaly/sub-anomaly :invalid-input :anomalies.scan/edn-parse-error
                             (ex-message e)
                             {:source source-label})))))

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
   path is a directory or `opts` names none; `standards-dir-refusal`
   checks the directory a scan with no pack compiles, the default
   included."
  [opts]
  (let [path (get opts :standards)]
    (when (and (some? path) (not (fs/directory? path)))
      (anomaly/sub-anomaly :invalid-input :anomalies.scan/standards-not-found
                           (messages/t :scan/standards-not-found {:path path})
                           {:standards path}))))

(defn- ^{:stratum 0} compiled-nothing?
  "True when `compiled`, a `compile-standards-pack` result, is a pack with
   no rule and no refused file."
  [compiled]
  (and (not (anomaly/anomaly? compiled))
       (empty? (get-in compiled [:pack :pack/rules]))
       (empty? (get compiled :rules-refused))))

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

(defn ^{:stratum 0} refusal-message
  "The line to print for `refusal`, a rule-source anomaly from this
   namespace: its message, with the file named for a pack that does not
   parse, whose message is the reader's alone."
  [refusal]
  (if (= :anomalies.scan/edn-parse-error (get refusal :anomaly/subtype))
    (messages/t :scan/edn-parse-error {:source  (get-in refusal [:anomaly/data :source])
                                       :message (get refusal :anomaly/message)})
    (get refusal :anomaly/message)))

(defn ^{:stratum 0} bundled-pack-url
  "The classpath URL of the bundled pack named `pack-ref`, or nil."
  [pack-ref]
  (io/resource (str "policy_pack/packs/" pack-ref ".pack.edn")))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} resolve-pack
  "Resolve a pack by name or path. Returns the loaded pack map, a
   `:not-found` anomaly (subtype `:anomalies.scan/pack-not-found`) when no
   file and no bundled pack has that name, the
   `:anomalies.scan/file-unreadable` anomaly when the path exists but
   cannot be read, such as a directory, a canonical `:invalid-input`
   anomaly (subtype `:anomalies.scan/edn-parse-error`) when the file exists
   but is malformed, or the `:anomalies.scan/pack-invalid` anomaly when it
   parses to something other than a pack (`pack-or-refusal`). A pack that
   cannot be used is not skipped: none of the rules asked for would run."
  [pack-ref]
  (cond
    (fs/exists? pack-ref)
    (pack-or-refusal pack-ref (safe-read-edn (str pack-ref) (read-source (str pack-ref) (str pack-ref))))

    :else
    (let [resource-path (str "policy_pack/packs/" pack-ref ".pack.edn")]
      (if-let [url (bundled-pack-url pack-ref)]
        (pack-or-refusal pack-ref (safe-read-edn resource-path (read-source resource-path url)))
        (anomaly/sub-anomaly :not-found :anomalies.scan/pack-not-found
                             (messages/t :scan/pack-not-found {:pack pack-ref})
                             {:pack pack-ref})))))

(defn ^{:stratum 1} pack-source
  "The file `resolve-pack` reads for `pack-ref`: the path when it exists,
   else the bundled pack's file when that lies on the filesystem, as it
   does when the CLI runs from source, or the jar that holds it, which
   may lie in the repo under review too. Nil for a bundled pack with no
   local file, or for a reference that resolves to nothing."
  [pack-ref]
  (if (fs/exists? pack-ref)
    (str pack-ref)
    (when-let [^java.net.URL url (bundled-pack-url pack-ref)]
      (let [file (case (.getProtocol url)
                   "file" url
                   "jar"  (.getJarFileURL ^java.net.JarURLConnection (.openConnection url))
                   nil)]
        (when (= "file" (some-> ^java.net.URL file .getProtocol))
          (str (io/file file)))))))

(defn ^{:stratum 1} standards-dir-refusal
  "The anomaly when `path`, the standards directory a scan with no pack
   compiles, would leave the scan with no rule to run and none refused:
   `standards-refusal`'s when it is not a directory, the default included,
   and the `:invalid-input` anomaly (subtype `:anomalies.scan/standards-empty`)
   when it compiles to no rule and refuses none, as a directory with no
   `.mdc` file does. Nil otherwise. Without this a scan or review that
   names no pack, run where the standards are missing, reports no findings
   with no rule run. A directory whose files all fail to compile, or that
   fails as a whole, is left to the scan, which refuses it and names each
   failure."
  [path]
  (or (standards-refusal {:standards path})
      (when (compiled-nothing? (policy-pack/compile-standards-pack path))
        (anomaly/sub-anomaly :invalid-input :anomalies.scan/standards-empty
                             (messages/t :scan/standards-empty {:path path})
                             {:standards path}))))

(defn ^{:stratum 1} load-repo-config
  "Load .miniforge/config.edn from the repo root. Returns nil if absent,
   the `:anomalies.scan/file-unreadable` anomaly if it exists but cannot be
   read, such as a directory, or a canonical `:invalid-input` anomaly
   (subtype `:anomalies.scan/edn-parse-error`) if the file is malformed."
  [repo-path]
  (let [path (fs/path repo-path repo-config-path)]
    (when (fs/exists? path)
      (safe-read-edn (str path) (read-source (str path) (str path))))))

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
   has, that cannot be read, or that is not a pack (`pack-or-refusal`), so
   none of its rules could run; nil otherwise. A pack file that does not parse is not
   reported here: the command fails on it when it loads the pack."
  [opts]
  (when-let [pack-ref (get opts :pack)]
    (let [pack (resolve-pack pack-ref)]
      (when (#{:anomalies.scan/pack-not-found :anomalies.scan/file-unreadable
               :anomalies.scan/pack-invalid}
             (:anomaly/subtype pack))
        pack))))
