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
(ns ai.miniforge.sandbox-client.accepted
  "Keep local create and action receipts independent of the replay transport."
  (:require
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.sandbox-client.local-path :as local-path]
   [ai.miniforge.sandbox-client.receipt-store :as store]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} remember! [settings result]
  (let [id (parse-uuid (get-in result [:value "operationId"]))
        pending {:outcome :uncertain :operation-id id}]
    (try
      (let [record (store/binding-for settings id)]
        (if (and record (store/missing? (:file (:result record))) (store/persist! record)) result pending))
      (catch Exception error
        (when-let [fatal (cleanup/fatal-cause error)] (cleanup/propagate! fatal))
        pending))))

(defn ^{:stratum 0} record-result! [{:keys [owner pins] :as local} receipt]
  (try
    (let [id (:operation receipt)
          body (store/encode pins id receipt)
          create (when body (store/binding-for (assoc local :enrollment owner) id))
          result (:result create)]
      (when (and result (store/missing? (:file create))
                 (store/persist! (assoc result :bytes (.getBytes (str (:prefix result) body) "UTF-8"))))
        true))
    (catch Exception error
      (when-let [fatal (cleanup/fatal-cause error)] (cleanup/propagate! fatal))
      nil)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} invoke! [client! settings command]
  (let [create? (= :create (first command))
        result (if (and create? (not (local-path/receipts-ready? settings)))
                 {:outcome :unavailable}
                 (client! (assoc settings :action-receipt! (partial store/lookup! settings)) command))]
    (if (and create? (= :accepted (:outcome result)))
      (remember! settings result)
      result)))
