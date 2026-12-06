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
(ns ai.miniforge.bb-test-runner.test-registration
  "Find bricks whose tests no project runs. `poly test` reaches a brick
   only through a project that contains it and `bb test` skips the
   development project, so only the projects under `projects/` count."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.bb-test-runner.messages :as msg]
            [ai.miniforge.bb-test-runner.project-bricks :as project-bricks]
            [ai.miniforge.bb-test-runner.workspace-config :as workspace-config]
            [babashka.fs :as fs]
            [clojure.set :as set]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} brick-test-dir
  "A brick's test source directory, relative to the brick."
  "test")

(def ^{:stratum 0} test-file-glob
  "Glob, relative to a brick's test directory, matching its test
   namespaces."
  "**_test.{clj,cljc}")

(def ^{:stratum 0} projects-dir
  "Workspace directory holding the deployable projects. The development
   project lives outside it, and `bb test` skips that one."
  "projects")

(def ^{:stratum 0} deps-file
  "The tools.deps file in a project directory that lists its bricks."
  "deps.edn")

(def ^{:stratum 0} workspace-config-file
  "The Polylith workspace settings file at the workspace root."
  "workspace.edn")

(defn ^{:stratum 0} untested-brick-findings
  [with-tests tested known]
  (let [untested (remove (set tested) with-tests)
        unlisted (vec (remove (set known) untested))
        stale (vec (remove (set untested) known))]
    {:unlisted unlisted
     :stale stale}))

(defn ^{:stratum 0} brick-list-report
  [heading bricks hint]
  (str/join \newline (concat [heading] (map #(str "  " %) bricks) [hint])))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} declares-test-dir?
  "True when a brick's DEPS-CONFIG lists its test directory among its
   `:test` alias's `:extra-paths`. Polylith reads a brick's tests only
   from those paths."
  [deps-config]
  (boolean (some #(= brick-test-dir (str (fs/normalize (fs/path %))))
                 (get-in deps-config [:aliases :test :extra-paths]))))

(defn ^{:stratum 1} bricks-with-tests
  [repo-root]
  (sort
   (for [dir project-bricks/brick-dirs
         :let [root (fs/path repo-root dir)]
         :when (fs/directory? root)
         brick (fs/list-dir root)
         :let [test-dir (fs/path brick brick-test-dir)]
         :when (and (fs/directory? test-dir)
                    (seq (fs/glob test-dir test-file-glob)))]
     (str dir "/" (fs/file-name brick)))))

(defn ^{:stratum 1} project-contained-bricks
  [repo-root]
  (let [workspace (workspace-config/read-workspace-config
                   (str (fs/path repo-root workspace-config-file)))
        projects (vec (for [project (sort (fs/list-dir (fs/path repo-root projects-dir)))
                            :let [deps-path (fs/path project deps-file)]
                            :when (fs/exists? deps-path)]
                        [(str (fs/file-name project))
                         (workspace-config/read-project-deps (str deps-path))]))]
    (or (first (filter anomaly/anomaly? (cons workspace (map second projects))))
        (reduce set/union
                #{}
                (for [[project-name deps-config] projects]
                  (project-bricks/project-tested-bricks
                   deps-config
                   (get-in workspace [:projects project-name :test])))))))

(defn ^{:stratum 1} untested-bricks-report
  [bricks]
  (brick-list-report (msg/system :log/untested-bricks)
                     bricks
                     (msg/system :log/untested-bricks-hint)))

(defn ^{:stratum 1} stale-known-untested-report
  [bricks known-list-location]
  (brick-list-report (msg/system :log/stale-known-untested-bricks)
                     bricks
                     (msg/system :log/stale-known-untested-bricks-hint
                                 known-list-location)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} workspace-tested-bricks
  [repo-root]
  (let [contained (project-contained-bricks repo-root)]
    (if (anomaly/anomaly? contained)
      contained
      (let [brick-configs (vec (for [brick-dir (sort contained)]
                                 [brick-dir (workspace-config/read-brick-deps
                                             (str (fs/path repo-root brick-dir deps-file)))]))]
        (or (first (filter anomaly/anomaly? (map second brick-configs)))
            (set (for [[brick-dir deps-config] brick-configs
                       :when (declares-test-dir? deps-config)]
                   brick-dir)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (untested-brick-findings (bricks-with-tests ".") (workspace-tested-bricks ".") [])

  :leave-this-here)
