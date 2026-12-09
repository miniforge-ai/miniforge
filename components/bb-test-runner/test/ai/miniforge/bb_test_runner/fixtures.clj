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
(ns ai.miniforge.bb-test-runner.fixtures
  "Project and brick deps configs for the project-bricks and
   test-registration tests."
  (:require [babashka.fs :as fs]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} project-deps
  "A project `deps.edn` config holding a `:local/root` dependency on each
   of LOCAL-ROOTS, written as projects under `projects/` write them, and
   one Maven dependency."
  [& local-roots]
  {:deps (into {'org.clojure/clojure {:mvn/version "1.12.0"}}
               (map (fn [root] [(symbol "ai.miniforge" (fs/file-name root))
                                {:local/root root}]))
               local-roots)})

(def ^{:stratum 0} brick-deps
  "A brick `deps.edn` config that declares its `test` directory, as
   Polylith requires for the brick's tests to run."
  {:paths ["src"]
   :aliases {:test {:extra-paths ["test"]}}})

;------------------------------------------------------------------------------ Rich Comment
(comment
  (project-deps "../../components/a")

  :leave-this-here)
