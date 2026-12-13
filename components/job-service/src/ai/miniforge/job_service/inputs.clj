;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester (christopher@miniforge.ai)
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
(ns ai.miniforge.job-service.inputs
  "Compile the trusted per-workflow input schemas at service startup."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-service.injected :as injected]
   [ai.miniforge.job-service.refusal :as refusal]
   [clojure.walk :as walk]
   [malli.core :as m]
   [malli.json-schema :as json-schema]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} object-schema? [schema]
  (let [text-keys? (volatile! true)]
    (m/walk schema (fn [node _ _ _]
                     (when (and (= :map (m/type node))
                                (not-every? (comp string? first) (m/children node)))
                       (vreset! text-keys? false))
                     node))
    (and (= :map (m/type schema)) @text-keys?)))

(defn- ^{:stratum 0} descriptor-document [schema]
  (walk/postwalk
   (fn [node] (if (map? node) (update-keys node #(if (keyword? %) (name %) %)) node))
   (assoc (json-schema/transform schema) :$schema "http://json-schema.org/draft-07/schema#")))

(defn- ^{:stratum 0} invalid-config [workflow]
  (refusal/refusal :invalid-input :anomalies.job-service/invalid-input-schema {:workflow workflow}))

(defn ^{:stratum 0} validate-request [svc {:keys [workflow inputs]}]
  (when-let [validate (:validate (get-in svc [:compiled-inputs workflow]))]
    (anomaly/let-ok [valid? (injected/called :workflow-inputs validate inputs)]
      (when-not (true? valid?)
        (refusal/error :invalid-input :anomalies.job-service/invalid-workflow-inputs :invalid-request {})))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} compile-one [workflow shape descriptor]
  (let [compiled (when descriptor
                   (injected/called :input-schema
                                    (fn []
                                      (let [schema (m/schema shape)]
                                        (when (object-schema? schema)
                                          {:validate (m/validator schema)
                                           :document (descriptor-document schema)})))))]
    (if (and (:validate compiled)
             (string? (contract/write-value contract/WorkflowDescriptor
                                            (assoc descriptor :input-schema (:document compiled)))))
      compiled
      (invalid-config workflow))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} configure [{:keys [workflows input-shapes] :as ports}]
  (let [published (into {} (map (juxt #(select-keys % [:id :version]) identity)) workflows)
        compiled (reduce-kv (fn [result workflow shape]
                              (let [schema (compile-one workflow shape (get published workflow))]
                                (if (anomaly/anomaly? schema) (reduced schema) (assoc result workflow schema))))
                            {} (or input-shapes {}))]
    (anomaly/let-ok [schemas compiled]
      (assoc ports :compiled-inputs schemas
             :workflows (mapv (fn [descriptor]
                                (if-let [document (get-in schemas [(select-keys descriptor [:id :version]) :document])]
                                  (assoc descriptor :input-schema document)
                                  descriptor))
                              workflows)))))

(comment
  (configure {:workflows [] :input-shapes {}}))
