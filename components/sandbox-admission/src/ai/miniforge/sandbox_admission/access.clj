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
(ns ai.miniforge.sandbox-admission.access
  "Check every object against the same current snapshot."
  (:require
   [ai.miniforge.sandbox-admission.intent :as intent]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} permits? [{:keys [checker snapshot principal targets]} record action kind id]
  (let [target {:tenant (get-in record [:actor :tenant]) :kind kind
                :project (get-in record [:objects :project]) :id id}]
    (if (= kind :sandbox/operation)
      (= :allow (checker snapshot principal action (assoc target :creator [:tenant (:person record)])))
      (let [object (get targets (keyword (name kind)))]
        (and (= target (dissoc object :creator))
             (= :allow (checker snapshot principal action object)))))))

(defn- ^{:stratum 0} intact? [{:keys [actor request objects digest] :as record}]
  (and (m/validate intent/Record record) (= digest (intent/fingerprint actor [request objects]))
       (= (:checksum record) (intent/fingerprint :immutable-record (dissoc record :checksum)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} inspectable? [context id record]
  (and (intact? record)
       (= id (:operation-id record))
       (= (get-in context [:principal :principal/tenant-id]) (get-in record [:actor :tenant]))
       (permits? context record :sandbox/read :sandbox/operation id)))

(defn ^{:stratum 1} readable? [context record]
  ;; A new login can recover the ID for this human. The queued session
  ;; remains immutable and never transfers its authority to the reader.
  (and (intact? record)
       (= (dissoc (intent/actor context) :session) (dissoc (:actor record) :session))
       (= (:person record) (get-in context [:snapshot :controllers (get-in record [:actor :principal])]))
       (permits? context record :sandbox/read :sandbox/operation (:operation-id record))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} creatable? [context {:keys [request objects] :as record}]
  (and (readable? context record)
       (= (merge objects (dissoc request :version :key)) (get-in context [:targets :plan]))
       (permits? context record :sandbox/create :sandbox/project (:project objects))
       (permits? context record :sandbox/plan :sandbox/definition (:definition objects))
       (permits? context record :sandbox/use :sandbox/dataset (:dataset objects))))
