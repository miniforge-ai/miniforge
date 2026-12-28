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
(ns ai.miniforge.sandbox-lifecycle.replay
  "Build a complete result from one authorized operation read. The source
   holds its read boundary through the final permission check. Check scope,
   each item or projection, and the complete response including derived fields."
  (:require
   [ai.miniforge.sandbox-lifecycle.cursor :as cursor]
   [ai.miniforge.sandbox-lifecycle.window :as window]
   [cheshire.core :as json]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} discover? [allowed? id]
  (or (nil? id) (true? (allowed? {:action :sandbox/discover :environmentId id}))))

(defn- ^{:stratum 0} visible? [context state allowed?]
  (and (cursor/binding? context) (= (:stream context) (:scope state)) (true? (allowed? (:scope state)))))

(defn- ^{:stratum 0} result [custody context page]
  (if-let [position (:through page)]
    (if-let [token (cursor/issue custody context position)]
      {:events (:events page) :nextCursor token}
      :unavailable)
    page))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} page [custody context state token allowed? & [limit]]
  (if (visible? context state allowed?)
    (if-let [position (if (nil? token) 0 (cursor/verify custody context token))]
      ;; Select positions independently of contents. Reserve one minimum
      ;; transport budget per event and keep the v1 cap on the whole page.
      (let [max-events 100 bytes-per-event 1024
            permit? #(and (discover? allowed? (get % "environmentId"))
                          (discover? allowed? (get % "sourceEnvironmentId")) (allowed? %))
            response
            (loop [n (if limit (min max-events (max 1 (quot limit bytes-per-event))) max-events)]
              (let [items (window/page state position n permit?)
                    reply (result custody context items)]
                (if (and limit (:through items) (map? reply)
                         (> (alength (.getBytes ^String (json/generate-string reply) "UTF-8")) limit))
                  (cond
                    (not (true? (allowed? reply))) :forbidden
                    (> n 1) (recur (quot n 2))
                    :else :unavailable)
                  reply)))]
        (if (and (or (not (map? response)) (true? (allowed? response)))
                 (visible? context state allowed?))
          response
          :forbidden))
      :invalid)
    :forbidden))

(defn ^{:stratum 1} snapshot [custody context state projection allowed?]
  (if (and (visible? context state allowed?) (true? (allowed? projection)))
    (if-let [token (cursor/issue custody context (:high state))]
      (let [id (get-in context [:stream "operationId"])
            response (assoc projection :position (:high state) :cursor token
                            ;; No cancellation handler is active. Never infer control from read access.
                            :operationRevision (:revision state) :operationId id :cancellable false
                            :eventsUrl (str "/v1/operations/" id "/events"))]
        (if (and (true? (allowed? response)) (visible? context state allowed?))
          response
          :forbidden))
      :unavailable)
    :forbidden))
