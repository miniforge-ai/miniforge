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
(ns ai.miniforge.sandbox-admin.view.operations
  "Following one operation."
  (:require
   [ai.miniforge.sandbox-admin.text :as text :refer [t]]
   [ai.miniforge.sandbox-admin.view.parts :as parts])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} settled-states #{"applied" "failed" "refused" "cancelled"})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} operation
  "One operation until it settles. An uncertain outcome is said to be one."
  [{:keys [scope refresh now]} {:keys [operationId action state reasonCode environmentId] :as op}]
  (parts/page
   {:scope scope :title (text/label :verb action) :refresh (when-not (settled-states state) refresh)}
   [:p#operation-state (parts/tag :operation state) " " (text/label :operation-help state)]
   (parts/panel (t :operation/title)
                (parts/facts :column/requested [:time {:datetime (:requestedAt op)} (:requestedAt op)]
                             :column/changed [:time {:datetime (:changedAt op)} (:changedAt op)]
                             :column/elapsed (text/elapsed (:requestedAt op)
                                                           (if (settled-states state) (Instant/parse (:changedAt op)) now))
                             :column/reason (when reasonCode [:code reasonCode])
                             :column/id [:code (str operationId)]))
   (when environmentId [:p [:a {:href (str "/environments/" environmentId)} (t :operation/environment)]])))
