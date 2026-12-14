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
(ns ai.miniforge.job-service-http.response
  "Ring responses: a record as job-contract writes it, or the contract's
   error body with this base's message for its code. No anomaly's message
   or data reaches a body."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.messages.interface :as messages]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} t
  (messages/create-translator "config/job-service-http/messages/en-US.edn" :job-service-http/messages))

(def ^{:stratum 0} statuses
  "The status of each error code an operation answers today. A code not
   listed, `forbidden` included, answers as `internal`."
  {:invalid-request 400 :not-authenticated 401 :not-found 404 :key-conflict 409 :stale 409 :cursor-ahead 409
   :cursor-diverged 409 :unsupported 422 :internal 500 :not-write-ready 503})

(def ^{:stratum 0} ok 200)

(def ^{:stratum 0} created 201)

(def ^{:stratum 0} accepted 202)

(def ^{:stratum 0} no-content 204)

(def ^{:stratum 0} method-not-allowed 405)

(def ^{:stratum 0} server-error
  "The lowest status that is the service's fault."
  500)

(def ^{:stratum 0} retry-after-seconds
  "How long a 503 asks the caller to wait before it retries."
  5)

(def ^{:stratum 0} retried
  "Statuses whose responses carry Retry-After."
  #{503})

(def ^{:stratum 0} json "application/json")

(def ^{:stratum 0} uncached
  "Headers every response carries: answers depend on the caller, so no
   cache may keep them."
  {"Cache-Control" "no-store"})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} supported-code
  [code]
  (if (contains? statuses code) code :internal))

(defn ^{:stratum 1} body
  "A Ring response of `status` holding `text` as `content-type`."
  [status content-type text]
  {:status status :headers (assoc uncached "Content-Type" content-type) :body text})

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} code
  "The error code `answer`, an anomaly, is sent as: its
   `:job-service/error` when `statuses` lists it, else `internal`."
  [answer]
  (supported-code (get-in answer [:anomaly/data :job-service/error])))

(defn ^{:stratum 2} error
  "The error response for `code`, with the message `message-key` names,
   by default the code's own; `status` overrides the code's status."
  ([code]
   (let [supported (supported-code code)]
     (error supported (keyword "error" (name supported)) (statuses supported))))
  ([code message-key status]
   (cond-> (body status json (contract/write-value contract/ErrorBody {:error code :message (t message-key)}))
     (contains? retried status) (assoc-in [:headers "Retry-After"] (str retry-after-seconds)))))

(defn ^{:stratum 2} record
  "A `status` response holding `value` as `schema` JSON; else the write's
   fault, for a value the contract does not let the service send."
  [status schema value]
  (let [text (contract/write-value schema value)]
    (if (anomaly/anomaly? text) text (body status json text))))

(defn ^{:stratum 2} attachment [bytes]
  (update (body ok "application/octet-stream" bytes) :headers assoc
          "Content-Disposition" "attachment" "X-Content-Type-Options" "nosniff"))

(comment
  (error :not-found)
  (record 200 contract/JobRef {:run-id (random-uuid)}))
