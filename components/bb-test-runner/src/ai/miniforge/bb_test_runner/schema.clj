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
(ns ai.miniforge.bb-test-runner.schema
  "Schemas for the parts of `workspace.edn` and project `deps.edn` files
   the untested-brick check reads.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Coordinates
  "Dependency coordinates by library name. A brick's carries `:local/root`."
  [:map-of :symbol [:map [:local/root {:optional true} :string]]])

(def ^{:stratum 0} BrickDeps
  "The part of a brick's `deps.edn` the check reads: its `:test` alias's
   `:extra-paths`, where Polylith finds the brick's tests."
  [:map
   [:aliases {:optional true}
    [:map
     [:test {:optional true}
      [:map [:extra-paths {:optional true} [:sequential :string]]]]]]])

(def ^{:stratum 0} WorkspaceConfig
  "The part of `workspace.edn` the check reads: the brick names each
   project's `:test` settings include or exclude."
  [:map
   [:projects {:optional true}
    [:map-of :string
     [:map
      [:test {:optional true}
       [:map
        [:include {:optional true} [:sequential :string]]
        [:exclude {:optional true} [:sequential :string]]]]]]]])

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ProjectDeps
  "The part of a project's `deps.edn` the check reads: its `:deps` and
   its `:test` alias's `:extra-deps`."
  [:map
   [:deps {:optional true} Coordinates]
   [:aliases {:optional true}
    [:map
     [:test {:optional true}
      [:map [:extra-deps {:optional true} Coordinates]]]]]])

;------------------------------------------------------------------------------ Rich Comment
(comment
  (require '[malli.core :as m])
  (m/validate ProjectDeps {:deps {'a/b {:local/root "../../components/b"}}})

  :leave-this-here)
