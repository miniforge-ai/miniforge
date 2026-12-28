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
(ns ai.miniforge.sandbox-data.delivery
  "Validate the pinned orders delivery and keep port failures private."
  (:require
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.sandbox-data.dataset :as dataset]
   [ai.miniforge.sandbox-data.seeding :as seeding]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} invoke! [ports ticket plan action call! run!]
  (try+
    (or (when (and (map? ports) (not (record? ports)) (not (sorted? ports))
                   (seeding/ticket? ticket) (dataset/valid-plan? plan) (fn? call!))
          (when-let [job (seeding/prepare ports ticket plan action)]
            (run! job call!)))
        (dataset/unavailable))
    (catch Object _
      (let [cause (cleanup/fatal-cause (:throwable &throw-context))]
        (cond
          (instance? Error cause) (throw cause)
          (instance? InterruptedException cause) (.interrupt (Thread/currentThread)))
        (dataset/unavailable)))))
