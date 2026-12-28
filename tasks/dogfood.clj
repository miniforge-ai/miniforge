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
(ns dogfood
  (:require
   [babashka.fs :as fs]
   [babashka.process :as p]
   [clojure.string :as str]
   [dogfood-command :as dogfood-command]
   [dogfood-env :as dogfood-env]
   [task-messages :as msg]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} prerequisite-status [args]
  (let [{:keys [spec-path run-flags]} (dogfood-command/split-args args)
        github-auth (dogfood-env/resolve-github-auth)
        backend-config (dogfood-env/read-edn-file dogfood-env/backends-edn-path)
        registry (dogfood-env/read-edn-file dogfood-env/runtime-backends-path)
        flag-backend (dogfood-command/flag-backend spec-path run-flags)
        backend (dogfood-env/run-backend backend-config spec-path flag-backend)
        known? (dogfood-env/known-backend? registry backend)
        command (dogfood-env/backend-command registry backend)
        backend-ok? (and known?
                         (or (nil? command) (dogfood-env/command-available? command)))
        kanban-moves (dogfood-env/uncommitted-moves)
        checks {:spec-exists (fs/exists? spec-path)
                :github-auth (some? github-auth)
                :llm-backend backend-ok?
                :git-clean (some? kanban-moves)}]
    {:spec-path spec-path
     :run-flags run-flags
     :github-auth github-auth
     :checks checks
     :kanban-moves kanban-moves
     :backend backend
     :backend-known? known?
     :backend-command command
     :backend-ok? backend-ok?}))

(defn- ^{:stratum 0} print-kanban-moves!
  "Name the spec moves the clean-tree check let through, if any, so the
   operator knows they still need a commit."
  [moves]
  (when (seq moves)
    (println (msg/t :dogfood/kanban-moves-uncommitted
                    {:paths (str/join (msg/t :list/separator) moves)}))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} check
  "Validate dogfooding prerequisites. Usage: bb dogfood:check [spec-path [run-flags...]]
   A `--backend` run flag is the backend the check checks, as it is the
   one the run would use."
  [& args]
  (println "🔍 Checking dogfooding prerequisites...")
  (let [{:keys [spec-path github-auth checks kanban-moves backend backend-known? backend-command backend-ok?]}
        (prerequisite-status args)
        label (dogfood-env/backend-label backend)]
    (print-kanban-moves! kanban-moves)
    (println "  target-spec:" spec-path)
    (doseq [[check passed?] checks]
      (println (format "  %s %s"
                       (if passed? "✅" "❌")
                       (name check))))
    (println (format "  %s backend"
                     (cond
                       backend-ok? (format "✅ %s (%s)" label (or backend-command (msg/t :dogfood/no-cli-needed)))
                       backend-known? (format "❌ %s (%s missing)" label backend-command)
                       :else (format "❌ %s (%s)" label (msg/t :dogfood/unknown-backend)))))
    (println (format "  %s github-auth-source"
                     (case (:source github-auth)
                       :env "✅ env:GITHUB_TOKEN"
                       :gh-auth "✅ gh auth token"
                       "❌ none")))
    (if (every? val checks)
      (do (println "\n✅ Ready for dogfooding!")
          (System/exit 0))
      (do (println "\n⚠️  Fix issues above before dogfooding")
          (System/exit 1)))))

(defn ^{:stratum 1} dry-run
  "Show the exact command that dogfood would execute.
   Usage: bb dogfood:dry-run [spec-path [run-flags...]]"
  [& args]
  (let [{:keys [spec-path run-flags github-auth checks kanban-moves backend]}
        (prerequisite-status args)
        dump-path (dogfood-env/stream-dump-path)
        ;; The LLM client opens the dump path in append mode but does
        ;; not create the parent dir; the printed command must match
        ;; the `run` fn's behavior (which calls `fs/create-dirs`
        ;; before launching) or a copy/paste would throw on the first
        ;; `open-stream-dump-writer` call.
        mkdir-prefix (str "mkdir -p "
                          (dogfood-command/shell-single-quote (str (fs/parent dump-path)))
                          " && ")
        env-prefix (cond-> ""
                     (= :gh-auth (:source github-auth))
                     (str "env GITHUB_TOKEN=$(gh auth token) ")
                     :always
                     (str "MF_STREAM_DUMP="
                          (dogfood-command/shell-single-quote dump-path)
                          " "))
        run-words (dogfood-command/run-command dogfood-command/shell-single-quote
                                               spec-path
                                               run-flags)
        command (str mkdir-prefix env-prefix (str/join " " run-words))]
    (print-kanban-moves! kanban-moves)
    (println "🤖 Dogfood dry run")
    (println "  spec:" spec-path)
    (println "  backend:" (dogfood-env/backend-label backend))
    (println "  github-auth:" (or (some-> github-auth :source name) "none"))
    (println "  stream-dump:" dump-path)
    (println)
    (println "Command:")
    (println command)
    (println)
    (println "Resume interrupted workflows with:")
    (println "bb miniforge resume <workflow-id>")
    (when-not (every? val checks)
      (println)
      (println "Prerequisite failures:")
      (doseq [[check passed?] checks
              :when (not passed?)]
        (println " -" (name check))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run
  "Run dogfooding via the development CLI.
   Usage: bb dogfood [spec-path [run-flags...]]

   Flags after the spec path go to `bb miniforge run` unchanged, e.g.
     bb dogfood work/x.spec.edn --no-pr

   If a previous run checkpointed, resume it with:
     bb miniforge resume <workflow-id>

   Do not restart the same spec unless there is no useful checkpoint."
  [& args]
  (let [{:keys [spec-path run-flags github-auth checks kanban-moves]}
        (prerequisite-status args)]
    (if (every? val checks)
      (let [_ (print-kanban-moves! kanban-moves)
            dump-path (dogfood-env/stream-dump-path)
            ;; LLM client (`open-stream-dump-writer`) opens the path
            ;; in append mode but does NOT create parent dirs.
            _ (fs/create-dirs (fs/parent dump-path))
            _ (println "📼 stream dump:" dump-path)
            extra-env (cond-> {"MF_STREAM_DUMP" dump-path}
                        (:token github-auth)
                        (assoc "GITHUB_TOKEN" (:token github-auth)))
            run-words (dogfood-command/run-command identity spec-path run-flags)
            proc (apply p/process
                        {:out :inherit
                         :err :inherit
                         :extra-env extra-env}
                        run-words)
            {:keys [exit]} @proc]
        (System/exit exit))
      (do
        (apply check args)
        (System/exit 1)))))
