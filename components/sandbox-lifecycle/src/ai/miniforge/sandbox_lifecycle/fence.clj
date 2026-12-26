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
(ns ai.miniforge.sandbox-lifecycle.fence
  "Match a decoded fenced intent against the current protected environment."
  (:require
   [ai.miniforge.sandbox-lifecycle.inspection :as inspection]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} check-action [action {:keys [checker snapshot principal]} row]
  (try+
    (checker snapshot principal action (:object row))
    (catch java.io.IOException _ :indeterminate)))

(defn- ^{:stratum 0} matches? [row body]
  (and (= (:revision row) (get body "expectedRevision"))
       (= (:lease-id row) (get body "leaseId"))
       (= (get-in row [:lease :lease/generation]) (get body "leaseGeneration"))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} check-fence [action actor row request]
  (case (inspection/permission actor row)
    :allow (case (check-action action actor row)
             :allow (if (matches? row (:body request)) (inspection/binding-status actor row) :conflict)
             :deny :forbidden
             :unavailable)
    :indeterminate :unavailable
    :not-found))
