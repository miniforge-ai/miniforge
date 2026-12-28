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
(ns ai.miniforge.cli.catalog.state
  "Public catalog ingress and durable attempt checkpoints."
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [cheshire.core :as json]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [malli.core :as m]
            [ai.miniforge.cli.messages :as messages]
            [ai.miniforge.response.interface :as response]
            [ai.miniforge.redaction.interface :as redaction]
            [ai.miniforge.release-executor.interface :as release]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} config-resource "config/cli/catalog.edn")

(def ^{:stratum 0} github-host "Canonical API host for the public catalog adapter." "github.com")

(def ^{:stratum 0} Config
  [:map
   [:target-repo :string] [:source-branch :string] [:state-branch :string]
   [:paths [:map-of :keyword :string]]
   [:policy [:map [:efforts [:set :string]] [:modes [:set :string]]]]
   [:template [:map
               [:baseline-guidance [:re #"(?s).*\{baseline_commit\}.*"]]
               [:retry-guidance {:optional true} [:string {:min 1}]]]]
   [:required-checks [:set :string]]
   [:copilot-approval-marker [:string {:min 1}]]
   [:max-new-attempts-per-day pos-int?]
   [:max-pr-age-hours pos-int?]
   [:max-review-requests pos-int?] [:review-retry-hours pos-int?]
   [:allowed-path-prefixes [:vector :string]]
   [:blocked-path-prefixes [:vector :string]]
   [:merge-policy :map]])

(def ^{:stratum 0} Ledger
  [:map [:schema_version [:= 1]]
   [:attempts [:vector [:map [:id :string] [:card_key :string] [:source_commit :string]
                        [:started_at :string] [:target_repo :string] [:branch :string]
                        [:baseline_commit :string]
                        [:status [:enum "running" "pr_open" "failed" "adopted" "tabled"]]]]]])

(defn ^{:stratum 0} empty-ledger [] {:schema_version 1 :attempts []})

(defn ^{:stratum 0} checked [contract value]
  (if (m/validate contract value)
    value
    (response/throw-anomaly! :anomalies/incorrect (messages/t :catalog/invalid-input) {})))

(defn ^{:stratum 0} json-file [path fallback]
  (if (fs/exists? path) (json/parse-string (slurp (str path)) true) fallback))

(def ^{:stratum 0} ^:dynamic *command-environment* nil)

(defn ^{:stratum 0} atomic-json! [path value]
  (let [path (fs/absolutize path)
        pending (str path ".pending")]
    (fs/create-dirs (fs/parent path))
    (spit pending (str (json/generate-string value {:pretty true}) "\n"))
    (fs/move pending path {:replace-existing true :atomic-move true})))

(defn ^{:stratum 0} state-path [root config kind]
  (let [base (fs/canonicalize root)
        path (fs/canonicalize (fs/path root (get-in config [:paths kind])))]
    (when-not (fs/starts-with? path base)
      (response/throw-anomaly! :anomalies/forbidden (messages/t :catalog/path-escape) {}))
    path))

(defn ^{:stratum 0} repository-id [url]
  (some-> (second (re-matches #"(?i)(?:https://github\.com/|git@github\.com:|ssh://git@github\.com/)([^/\s]+/[^/\s]+?)(?:\.git)?" url))
          str/lower-case))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} execute! [directory & args]
  (let [result (apply process/sh {:dir (str directory) :env (or *command-environment* (release/local-git-env))
                                  :extra-env (cond-> (release/without-repository-env (:extra-env process/*defaults*))
                                               (= "gh" (first args)) (assoc "GH_HOST" github-host))} args)]
    (when-not (zero? (:exit result))
      (binding [*out* *err*] (println (redaction/redact (:err result))))
      (response/throw-anomaly! :anomalies/fault (messages/t :catalog/command-failed)
                               {:command (first args) :exit (:exit result)}))
    (str/trim (:out result))))

(defn ^{:stratum 1} configuration []
  (checked Config (edn/read-string (slurp (io/resource config-resource)))))

(defn ^{:stratum 1} snapshot [root config]
  (let [catalog (json-file (state-path root config :catalog) nil)
        packet (json-file (state-path root config :assessment) nil)
        decisions (json-file (state-path root config :decisions) {})
        ledger (checked Ledger (json-file (state-path root config :ledger) (empty-ledger)))]
    (when-not (and (= 1 (:schema_version catalog))
                   (= (:target-repo config) (:target packet))
                   (vector? (:cards catalog)) (vector? (:assessments packet)))
      (response/throw-anomaly! :anomalies/incorrect (messages/t :catalog/invalid-input) {}))
    {:catalog catalog :packet packet :decisions decisions :ledger ledger}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} verify-source! [source config]
  (checked [:= (str (fs/canonicalize source))] (execute! source "git" "rev-parse" "--show-toplevel"))
  (doseq [options [["--all"] ["--push" "--all"]]]
    (let [urls (apply execute! source "git" "remote" "get-url" (conj options "origin"))]
      (checked [:vector {:min 1} [:= (str/lower-case (:target-repo config))]]
               (mapv repository-id (str/split-lines urls))))))

(defn ^{:stratum 2} persist! [root config ledger]
  (let [path (state-path root config :ledger)
        branch (execute! root "git" "branch" "--show-current")]
    (when-not (= branch (:state-branch config))
      (response/throw-anomaly! :anomalies/incorrect (messages/t :catalog/wrong-state-branch) {}))
    (atomic-json! path ledger)
    (execute! root "git" "add" "--" (get-in config [:paths :ledger]))
    (when (seq (execute! root "git" "diff" "--cached" "--name-only"))
      (execute! "." "bb" "catalog:sign" (str root) "state" (messages/t :catalog/checkpoint-message)))
    (execute! root "git" "push" "origin" (str "HEAD:" (:state-branch config)))))
