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
(ns dogfood-env
  "What `bb dogfood` reads from the environment before a run: GitHub
   auth, whether the tracked tree is clean, the configured LLM backend
   and the command it needs, and the per-run stream-dump path."
  (:require
   [babashka.fs :as fs]
   [babashka.process :as p]
   [clojure.edn :as edn]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} command-available? [cmd]
  (zero? (:exit (p/sh {:continue true :out :discard :err :discard} "which" cmd))))

(defn ^{:stratum 0} git-clean?
  "True when the working tree and the index both match HEAD. Untracked
   files do not count."
  []
  (and (zero? (:exit (p/sh {:continue true :out :discard :err :discard}
                           "git" "diff" "--quiet")))
       (zero? (:exit (p/sh {:continue true :out :discard :err :discard}
                           "git" "diff" "--cached" "--quiet")))))

(def ^{:stratum 0} backends-edn-path
  "Backend metadata, read as a file since the bb task classpath does not
   include the CLI resources dir."
  "bases/cli/resources/config/cli/backends.edn")

(defn ^{:stratum 0} miniforge-home-override
  "`value` when it is set and not blank, else nil. The CLI reads
   MINIFORGE_HOME the same way, so a blank value counts as unset."
  [value]
  (when-not (str/blank? value) value))

(defn ^{:stratum 0} read-edn-file
  "The EDN value in the file at `path`, or nil when the file is missing
   or cannot be read as EDN."
  [path]
  (when (fs/exists? path)
    (try
      (edn/read-string (slurp (str path)))
      (catch Exception _ nil))))

(defn ^{:stratum 0} backend-command
  "CLI command a backend needs on PATH, or nil if the backend is unknown."
  [backend-config backend]
  (get-in backend-config [:backend/specs backend :command]))

(defn ^{:stratum 0} backend-keyword
  "The backend keyword a configured value names. A string or symbol, as an
   older `config set` wrote, becomes the keyword of its full text, as the
   CLI's `get-llm-backend` reads it."
  [value]
  (if (or (string? value) (symbol? value))
    (keyword (str value))
    value))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} gh-authenticated? []
  (and (command-available? "gh")
       (zero? (:exit (p/sh {:continue true :out :discard :err :discard}
                           "gh" "auth" "status")))))

(defn- ^{:stratum 1} miniforge-home []
  (or (miniforge-home-override (System/getenv "MINIFORGE_HOME"))
      (str (fs/home) "/.miniforge")))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} stream-dump-path
  "Per-run timestamped path the LLM client tees every stream line to.

   The 2026-06-06 review-redirect-convergence dogfood (`adhoc-
   2073513324`) hit reviewer-LLM stream-idles whose root cause was
   ambiguous between (a) the provider going genuinely silent on the
   wire and (b) the Claude CLI stream parser dropping tokens during
   long output. Capturing every line the LLM client sees on stdin lets
   the next post-mortem distinguish the two — if the dump grows during
   the silent gap it's parser drift; if it doesn't it's provider
   silence.

   Single append-mode file per run; all phase agents share it (the
   reviewer's section is the one of interest after a stream-idle).
   Path printed before the run so the operator can tail it live."
  []
  (let [ts (.format (java.time.format.DateTimeFormatter/ofPattern
                     "yyyyMMdd-HHmmss-SSS")
                    (java.time.LocalDateTime/now))]
    (str (miniforge-home) "/stream-dumps/dogfood-" ts ".log")))

(defn ^{:stratum 2} configured-backend
  "Resolve the active LLM backend the way a real run does: MINIFORGE_LLM_BACKEND
   overrides everything (matches cli.config/load-merged-config, which applies
   the env var as an override over the file), then the user config file, then
   the shipped default in backends.edn (OpenCode). The value found is read
   with `backend-keyword`."
  [backend-config]
  (backend-keyword
   (or (some-> (System/getenv "MINIFORGE_LLM_BACKEND") keyword)
       (get-in (read-edn-file (str (miniforge-home) "/config.edn")) [:llm :backend])
       (get-in backend-config [:backend/defaults :current]))))

(defn ^{:stratum 2} resolve-github-auth
  "The GitHub token a run would use and where it came from:
   `{:source :env :token ...}` when `GITHUB_TOKEN` is set, else
   `{:source :gh-auth :token ...}` when gh is logged in and
   `gh auth token` prints a token, else nil."
  []
  (let [env-token (System/getenv "GITHUB_TOKEN")]
    (cond
      (some? env-token)
      {:source :env
       :token env-token}

      (gh-authenticated?)
      (let [{:keys [exit out]} (p/sh {:continue true :out :string :err :discard}
                                     "gh" "auth" "token")
            token (some-> out str/trim not-empty)]
        (when (and (zero? exit) token)
          {:source :gh-auth
           :token token}))

      :else
      nil)))
