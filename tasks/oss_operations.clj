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
(ns oss-operations
  "Host setup and publication tasks for the scheduled improvement loop."
  (:require [babashka.cli :as cli]
            [babashka.fs :as fs]
            [babashka.process :as process]
            [catalog-policy :as isolation]
            [catalog-search :as search]
            [catalog-signing :as signing]
            [cheshire.core :as json]
            [clojure.string :as str]
            [malli.core :as m]
            [ai.miniforge.bb-config.interface :as config]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} factory-email
  "The temporary repository identity must match the principal in its allowed signers file."
  "factory@miniforge.ai")

(def ^{:stratum 0} ToolVersions [:map [:markdownlint-cli :string] [:opencode :string]])

(def ^{:stratum 0} PublicationConfig [:map [:state-branch [:string {:min 1}]]])

(defn ^{:stratum 0} signing-key [job]
  (str (fs/path job "catalog-worker")))

(defn ^{:stratum 0} trusted-signers [job]
  ;; This file stays on the host, outside the job mount.
  (str (fs/path (fs/parent job) "trusted-signers")))

(defn ^{:stratum 0} checked [schema value]
  (if (m/validate schema value) value
      (throw (ex-info (str :catalog/invalid-input) {:contract schema}))))

(defn ^{:stratum 0} command! [directory & argv]
  (apply process/shell {:dir directory :out :inherit :err :inherit} argv))

(defn ^{:stratum 0} current-branch [directory]
  (str/trim (:out (process/shell {:dir directory :out :string} "git" "branch" "--show-current"))))

(defn ^{:stratum 0} staged? [directory]
  (seq (str/trim (:out (process/shell {:dir directory :out :string} "git" "diff" "--cached" "--name-only")))))

(defn ^{:stratum 0} successful-turn? [attempts id status]
  (let [matches (filter #(= id (:id %)) attempts)
        record (first matches)]
    (cond
      (str/blank? id) (contains? #{"no_candidate" "daily_budget"} status)
      (not= 1 (count matches)) false
      (= "tabled" (:status record)) (contains? #{"factory_reported_already_satisfied" "baseline_already_satisfied"}
                                              (:reason record))
      (= "adopted" (:status record)) (and (true? (:experiment_passed record)) (not (str/blank? (:merge_commit record))))
      (= "pr_open" (:status record)) (true? (:experiment_passed record))
      :else false)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} check-outcome! [args]
  (let [[state id status] args
        policy (config/load "bases/cli/resources/config/cli/catalog.edn")
        path (fs/path state (get-in policy [:paths :ledger]))
        attempts (when (fs/exists? path) (:attempts (json/parse-string (slurp (str path)) true)))]
    (when-not (successful-turn? attempts id status)
      (throw (ex-info (str :catalog/unsuccessful-turn) {:attempt-id id :cycle-status status})))))

(defn ^{:stratum 1} configure-repository! [directory name email]
  (command! directory "git" "config" "user.name" name)
  (command! directory "git" "config" "user.email" email))

(defn ^{:stratum 1} issue-key! [job]
  (let [anchor (trusted-signers job)
        key (signing-key job)
        issued (signing-key (fs/parent job))]
    (try
      (command! "." "ssh-keygen" "-q" "-t" "ed25519" "-N" "" "-f" issued)
      (spit anchor (str factory-email " " (slurp (str issued ".pub"))))
      (fs/move (str issued ".pub") (str key ".pub"))
      (fs/move issued key)
      (finally (fs/delete-if-exists issued)))))

(defn ^{:stratum 1} worker-signing! [source temp]
  (let [lifetime (:catalog/signing-lifetime-seconds (isolation/load-policy isolation/resource))
        key (signing-key temp)
        socket (str key ".sock")
        public (str key ".pub")
        allowed (str key ".allowed")]
    (process/shell {:out :string} "ssh-agent" "-a" socket "-t" (str lifetime) "-s")
    (try
      (process/shell {:extra-env {"SSH_AUTH_SOCK" socket}} "ssh-add" key)
      (finally (fs/delete-if-exists key)))
    (spit allowed (str factory-email " " (slurp public)))
    (doseq [[setting value] [["gpg.format" "ssh"] ["gpg.ssh.allowedSignersFile" allowed]
                             ["user.signingkey" public] ["commit.gpgsign" "true"]]]
      (command! source "git" "config" "--local" setting value))
    socket))

(defn ^{:stratum 1} verify-bundle! [repository sha bundle signers]
  ;; Read Git configuration only from the trusted checkout. Never check out a worker tree.
  (command! repository "git" "-c" "fetch.fsckObjects=true" "fetch" "--no-tags" "--no-recurse-submodules" bundle "HEAD")
  (let [trust (str "gpg.ssh.allowedSignersFile=" signers)
        ;; ssh-keygen checks the signature, not a signing program the host's Git configuration names.
        checker "gpg.ssh.program=ssh-keygen"
        ;; %G? is G only for a good signature. Require the issued principal and the exact commit too.
        proof "--format=%H:%G?:%GS"
        verified (process/shell {:dir repository :out :string}
                                "git" "-c" trust "-c" checker "log" "-1" proof "FETCH_HEAD" "--")]
    (checked [:= (str sha ":G:" factory-email)] (str/trim (:out verified)))))

(defn ^{:stratum 1} setup-factory! []
  ;; Exercise the release executor's required Git option before any model work.
  (command! "." "git" "--no-lazy-fetch" "rev-parse" "--verify" "HEAD")
  (let [versions (checked ToolVersions (json/parse-string (slurp ".github/tool-versions.json") true))]
    (command! "." "npm" "install" "--global" (str "markdownlint-cli@" (:markdownlint-cli versions))
               (str "opencode-ai@" (:opencode versions)))
    (search/prepare! (:catalog/ripgrep (isolation/load-policy isolation/resource))
                     (System/getenv "NPM_CONFIG_PREFIX"))
    (process/shell {:out :string :err :inherit
                    :extra-env {"OPENCODE_PURE" "1" "OPENCODE_DISABLE_PROJECT_CONFIG" "1"}}
                   "opencode" "models" "--refresh")
    (command! "." "bb" "setup:hooks")))

(defn ^{:stratum 1} push-staged! [root branch message]
  (when (staged? root)
    (signing/sign! root ["state" message] (System/getenv))
    (command! root "git" "push" "origin" (str "HEAD:" branch))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} verify-worker! [[result bundle signers]]
  (let [record (json/parse-string (slurp result) true)]
    (checked [:enum "prepared" "failed" "tabled"] (:status record))
    (when (= "prepared" (:status record))
      (verify-bundle! "." (checked [:re #"^[a-f0-9]{40}\z"] (get-in record [:prepared :commit-sha])) bundle signers))))

(defn ^{:stratum 2} discovery! [[root outcome run]]
  (checked [:= signing/state-branch] (current-branch root))
  (command! "." "gh" "auth" "setup-git")
  (when (fs/directory? (fs/path root "cache")) (command! root "git" "add" "--" "cache"))
  (when (= "success" outcome)
    (command! root "git" "add" "--" "site")
    (when (fs/directory? (fs/path root "history")) (command! root "git" "add" "--" "history")))
  (push-staged! root signing/state-branch (str "Refresh catalog state for run " run)))

(defn ^{:stratum 2} publish! [args]
  (let [opts (cli/parse-opts args)
        root (str (fs/absolutize (:state opts)))
        policy (checked PublicationConfig (config/load "bases/cli/resources/config/cli/catalog.edn"))
        branch (:state-branch policy)]
    (checked [:= branch] (current-branch root))
    (command! "." "python3" "eval/oss-adoption/discovery/catalog.py" root "--action" "project")
    (command! root "git" "add" "--" "site")
    (push-staged! root branch "Publish implementation outcomes")))

(defn ^{:stratum 2} configure! [args]
  (let [opts (cli/parse-opts args)]
    (configure-repository! (:source opts) "Miniforge improvement factory" factory-email)
    (when (:state opts) (configure-repository! (:state opts) "Miniforge catalog" "catalog@miniforge.ai"))
    (when (:authenticate opts) (command! (:source opts) "gh" "auth" "setup-git"))
    (when (:worker opts)
      (worker-signing! (:source opts) (System/getenv "RUNNER_TEMP")))))
