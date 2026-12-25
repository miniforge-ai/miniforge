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
   auth, whether the tracked tree is clean, the LLM backend the run would
   use and the command it needs, and the per-run stream-dump path."
  (:require
   [babashka.fs :as fs]
   [babashka.process :as p]
   [clojure.edn :as edn]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} work-prefix
  "Path prefix shared by all working specs moved through the kanban board."
  "work/")

(def ^{:stratum 0} kanban-folders
  "Policy table: a deletion under `work-prefix` whose basename lives in one
   of these folders is a kanban move, not a dirty-tree violation.

   The three folders represent the full set of valid kanban destinations
   a spec can be moved to — in-progress, done, or failed."
  ["work/in-progress/" "work/done/" "work/failed/"])

(defn ^{:stratum 0} command-available? [cmd]
  (zero? (:exit (p/sh {:continue true :out :discard :err :discard} "which" cmd))))

(def ^{:stratum 0} backends-edn-path
  "The CLI's backend catalog, which names the shipped default backend. Read
   as a file since the bb task classpath does not include the CLI resources
   dir."
  "bases/cli/resources/config/cli/backends.edn")

(def ^{:stratum 0} runtime-backends-path
  "The backend registry `miniforge run` and `miniforge doctor` check a
   backend against (the llm component's `backends`), read as a file for the
   same reason. It lists every backend a run accepts and whether each runs
   through a CLI."
  "components/llm/resources/llm/backends.edn")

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

(defn ^{:stratum 0} known-backend?
  "True when the runtime `registry` lists `backend`. A run on any other
   value stops before its first phase."
  [registry backend]
  (contains? registry backend))

(defn ^{:stratum 0} backend-command
  "The command a run on `backend` needs on PATH, from the runtime
   `registry`: the entry's `:cmd` when it runs through a CLI
   (`:requires-cli?`), nil when it needs none or is not listed."
  [registry backend]
  (let [{:keys [cmd requires-cli?]} (get registry backend)]
    (when requires-cli? cmd)))

(defn ^{:stratum 0} backend-label
  "`backend` as `bb dogfood` prints it: a keyword without its colon,
   namespace kept, \"none\" for nil, and any other value as EDN, so a
   string shows its quotes."
  [backend]
  (cond
    (keyword? backend) (subs (str backend) 1)
    (nil? backend) "none"
    :else (pr-str backend)))

(defn ^{:stratum 0} backend-keyword
  "The backend keyword a configured value names. A string or symbol, as an
   older `config set` wrote, becomes the keyword of its full text, as the
   CLI's `get-llm-backend` reads it."
  [value]
  (if (or (string? value) (symbol? value))
    (keyword (str value))
    value))

(defn- ^{:stratum 0} settings-backend
  [{:keys [env-backend user-config backend-config]}]
  (or (some-> env-backend keyword)
      (get-in user-config [:llm :backend])
      (get-in backend-config [:backend/defaults :current])))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} kanban-moves
  "Returns a vector of moved paths when every entry in `unstaged-lines` is
   a kanban move, [] when there are no changes, or nil when any change is
   not a kanban move or any staged change exists in `staged-lines`.

   A kanban move is a deletion (status D) of a path under `work-prefix`
   whose basename is present in at least one entry of `kanban-folders`
   according to `exists?`.

   Pure: `unstaged-lines` and `staged-lines` are the raw lines produced by
   `git diff --name-status`; `exists?` is a predicate injected by the
   caller so the function has no filesystem dependency."
  [unstaged-lines staged-lines exists?]
  (cond
    (seq staged-lines)
    nil

    (empty? unstaged-lines)
    []

    :else
    (reduce (fn [acc line]
              (let [[status path] (str/split line #"\t" 2)
                    basename (when (string? path) (fs/file-name path))]
                (if (and (= status "D")
                         (string? path)
                         (str/starts-with? path work-prefix)
                         basename
                         (some #(exists? (str % basename)) kanban-folders))
                  (conj acc path)
                  (reduced nil))))
            []
            unstaged-lines)))

(defn- ^{:stratum 1} gh-authenticated? []
  (and (command-available? "gh")
       (zero? (:exit (p/sh {:continue true :out :discard :err :discard}
                           "gh" "auth" "status")))))

(defn- ^{:stratum 1} miniforge-home []
  (or (miniforge-home-override (System/getenv "MINIFORGE_HOME"))
      (str (fs/home) "/.miniforge")))

(defn ^{:stratum 1} select-backend
  "The backend a run uses, in the order `miniforge run` chooses one: the
   run's `--backend` flag (`flag-backend`, the keyword the run reads it
   as), then the spec's own `:spec/llm-backend`, then `env-backend` (the
   value of MINIFORGE_LLM_BACKEND), then the user config's
   `[:llm :backend]`, then the shipped default in `backend-config`. The
   flag and the spec's value are taken as written, since a run refuses a
   spec whose backend is not a keyword; the others are read with
   `backend-keyword`, as the CLI reads them."
  [{:keys [flag-backend spec] :as sources}]
  (cond
    (some? flag-backend) flag-backend
    (:spec/llm-backend spec) (:spec/llm-backend spec)
    :else (backend-keyword (settings-backend sources))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} git-clean?
  "Returns {:clean? bool :kanban-moves vec-or-nil}.

   :clean? is true when the working tree has no tracked changes, or when its
   only unstaged changes are kanban moves (deletions of spec files under
   work/ that have already been placed in a kanban folder).

   :kanban-moves is a non-empty vector of the moved paths when the only
   changes are kanban moves, nil in all other cases (clean tree with no
   changes, or any non-kanban change present)."
  []
  (let [unstaged (-> (p/sh {:continue true :out :string :err :discard}
                           "git" "diff" "--name-status")
                     :out)
        staged   (-> (p/sh {:continue true :out :string :err :discard}
                           "git" "diff" "--cached" "--name-status")
                     :out)
        u-lines  (remove str/blank? (str/split-lines (or unstaged "")))
        s-lines  (remove str/blank? (str/split-lines (or staged "")))
        km       (kanban-moves u-lines s-lines fs/exists?)]
    {:clean?       (some? km)
     :kanban-moves (not-empty km)}))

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

(defn ^{:stratum 2} run-backend
  "The backend `miniforge run <spec-path>` would use: `select-backend` over
   `flag-backend` (the run's `--backend` value, or nil), the EDN spec at
   `spec-path`, MINIFORGE_LLM_BACKEND and the user config. A workflow
   definition's own `:llm-backend`, which a run reads after the flag and
   before the spec, is not read here."
  [backend-config spec-path flag-backend]
  (select-backend {:flag-backend flag-backend
                   :spec (read-edn-file spec-path)
                   :env-backend (System/getenv "MINIFORGE_LLM_BACKEND")
                   :user-config (read-edn-file (str (miniforge-home) "/config.edn"))
                   :backend-config backend-config}))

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
