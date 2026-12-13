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
(ns ai.miniforge.job-service.artifact-content
  "Verify that the artifact byte snapshot matches the run's authorized reference."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-service.evidence :as evidence]
   [ai.miniforge.job-service.refusal :as refusal])
  (:import
   [java.math BigInteger]
   [java.security MessageDigest]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Content
  [:map {:closed true}
   [:artifact-id :uuid]
   [:bytes [:fn bytes?]]])

(defn- ^{:stratum 0} digest-of [^bytes body]
  (format "%064x" (BigInteger. 1 (.digest (MessageDigest/getInstance "SHA-256") body))))

(defn- ^{:stratum 0} invalid []
  (refusal/refusal :fault :anomalies.job-service/invalid-evidence {}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} verified [{:keys [sha256 size-bytes]} ^bytes content]
  (let [snapshot (when (= size-bytes (alength content)) (aclone content))]
    (if (and snapshot (= sha256 (digest-of snapshot)))
      snapshot
      (invalid))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} read-bytes [svc material run-id {:keys [artifact-id size-bytes] :as reference}]
  (let [limit (:artifact-content-limit svc)]
    (if (and limit (<= size-bytes limit))
      (anomaly/let-ok [answer (evidence/read-record
                               svc material run-id
                               {:evidence/operation :artifact-content :evidence/artifact-id artifact-id
                                :evidence/size-bytes size-bytes}
                               Content)]
        (verified reference (:bytes answer)))
      (refusal/error :unsupported :anomalies.job-service/artifact-content-unavailable :unsupported {}))))

(comment
  (digest-of (.getBytes "fixture" "UTF-8")))
