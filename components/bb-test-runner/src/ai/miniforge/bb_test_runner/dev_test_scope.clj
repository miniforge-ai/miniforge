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
(ns ai.miniforge.bb-test-runner.dev-test-scope
  "Whether a change needs the development tests: those under
   `development/test`, which are in no project, so Polylith's change
   detection never selects them."
  (:require [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private covered-paths
  "What the development tests cover, as paths from the repository root: the
   code they load and the repository files they read."
  {:directories ["development/" "tasks/" ".github/"]
   :files       #{"build.clj" "compile_bricks.clj" "bb.edn" "deps.edn"
                  "workspace.edn" ".miniforge/config.edn"}})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} dev-tests-needed?
  "Whether the development tests cover one of `changed-paths`, which are
   relative to the repository root."
  [changed-paths]
  (let [{:keys [directories files]} covered-paths
        covered? (fn [path]
                   (or (contains? files path)
                       (some #(str/starts-with? path %) directories)))]
    (boolean (some covered? changed-paths))))

(comment
  (dev-tests-needed? ["tasks/release.clj"])
  (dev-tests-needed? ["components/x/deps.edn"]))
