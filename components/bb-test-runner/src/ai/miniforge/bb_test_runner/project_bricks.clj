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
(ns ai.miniforge.bb-test-runner.project-bricks
  "Which bricks a project tests, from its `deps.edn` and its `:test`
   settings in `workspace.edn`."
  (:require [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} brick-dirs
  "Workspace directories whose subdirectories are bricks."
  ["bases" "components"])

(def ^{:stratum 0} project-workspace-root
  "The workspace root as a project under `projects/` reaches it. Polylith
   reads a project's `:local/root` as a brick only below this prefix."
  "../../")

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} local-root->brick-dir
  "The workspace-relative brick directory a project's `:local/root`
   coordinate names, read as Polylith reads it: the path after
   `../../` when that starts with `bases/` or `components/`, such as
   `components/anomaly` for `../../components/anomaly`. Nil otherwise."
  [local-root]
  (when (str/starts-with? local-root project-workspace-root)
    (let [brick-dir (subs local-root (count project-workspace-root))]
      (when (some #(str/starts-with? brick-dir (str % "/")) brick-dirs)
        brick-dir))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} project-tested-bricks
  "The brick directories a project with DEPS-CONFIG tests: the
   `:local/root` bricks in its `:deps` and in its `:test` alias's
   `:extra-deps`, less those TEST-SETTINGS, its `:test` entry in
   `workspace.edn`, excludes or, given an `:include`, leaves out."
  [deps-config test-settings]
  (let [coords (concat (vals (:deps deps-config))
                       (vals (get-in deps-config [:aliases :test :extra-deps])))
        excluded (set (:exclude test-settings))
        included (some-> (:include test-settings) set)]
    (set (for [coord coords
               :let [brick-dir (some-> (:local/root coord) local-root->brick-dir)
                     brick (some-> brick-dir (str/split #"/" 2) second)]
               :when (and brick-dir
                          (not (excluded brick))
                          (or (nil? included) (included brick)))]
           brick-dir))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (local-root->brick-dir "../../components/anomaly")
  (project-tested-bricks {:deps {'a/b {:local/root "../../components/b"}}} nil)

  :leave-this-here)
