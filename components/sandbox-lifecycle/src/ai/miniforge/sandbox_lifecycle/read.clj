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
(ns ai.miniforge.sandbox-lifecycle.read
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-lifecycle.cursor :as cursor]
   [ai.miniforge.sandbox-lifecycle.recording :as audit]
   [ai.miniforge.sandbox-lifecycle.replay :as replay]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} render [custody context row request allowed?]
  (let [{:keys [state projection]} (:ledger/entry row)
        discover? #(or (nil? %) (true? (allowed? {:action :sandbox/discover :environmentId %})))
        permit? #(and (discover? (get % "environmentId")) (discover? (get % "sourceEnvironmentId")) (allowed? %))]
    (cond
      (anomaly/anomaly? row) :unavailable
      (= store/absent row) :missing
      (= :snapshot request)
      (let [view (if (discover? (:environmentId projection)) projection (dissoc projection :environmentId))]
        (replay/snapshot custody context state view allowed?))
      :else (replay/page custody context state (:cursor request) permit? (:response-limit request)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} authorized [open custody context request allowed?]
  (let [scope (:stream context)]
    (cond
      (not (true? (allowed? scope))) :forbidden
      (not (or (= request :snapshot)
               (and (map? request) (not (record? request)) (not (sorted? request))
                    (contains? request :cursor)
                    (or (= 1 (count request))
                        (and (= 2 (count request)) (pos-int? (:response-limit request))))))) :invalid
      :else
      (let [db (open)
            row (if (anomaly/anomaly? db) db (audit/load! db custody scope))
            result (render custody context row request allowed?)]
        (if (true? (allowed? scope)) result :forbidden)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} fetch!
  "Use a fresh pinned ledger under the trusted service's authorization
   read boundary. Return only the complete projection or the complete page."
  [open custody context request allowed?]
  (try+
    (if (cursor/binding? context)
      (authorized open custody context request allowed?)
      :forbidden)
    (catch java.io.IOException _ :unavailable)))
