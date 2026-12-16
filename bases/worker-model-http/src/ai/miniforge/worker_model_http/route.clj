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
(ns ai.miniforge.worker-model-http.route
  "Check the sandbox request before crossing into the governed model executor."
  {:miniforge/runtime :jvm-only}
  (:require
   [ai.miniforge.worker-model-http.json :as json]
   [ai.miniforge.worker-model-http.request :as request]
   [ai.miniforge.worker-model-http.response :as response]
   [ai.miniforge.worker-model.interface :as model]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} guarded-prepare [prepare! token profile input]
  (try+
    (prepare! token profile input)
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      ::unavailable)
    (catch Exception _ ::unavailable)))

(defn- ^{:stratum 0} effect-error [status code id]
  (assoc-in (response/error status code) [:headers "x-miniforge-effect-id"] (str id)))

(defn- ^{:stratum 0} retained-id [anomaly]
  (let [{:effect/keys [id state]} (:anomaly/data anomaly)]
    (when (and (= :conflict (:anomaly/type anomaly))
               (uuid? id) (#{:committing :unknown-outcome :succeeded :failed :reconciled} state))
      id)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} dispatch! [ports prepare! profile token input]
  (let [prepared (guarded-prepare prepare! token profile input)
        id (if (uuid? prepared) prepared (:model/effect-id prepared))
        resolved-profile (get prepared :model/profile profile)
        pending (retained-id prepared)]
    (cond
      (or (= ::unavailable prepared) (#{:unavailable :fault :timeout} (:anomaly/type prepared)))
      (response/error 503 "model_authority_unavailable")
      pending (effect-error 409 "model_request_already_claimed" pending)
      (= :conflict (:anomaly/type prepared)) (response/error 409 "model_request_conflict")
      (not (uuid? id)) (response/error 403 "model_request_refused")
      :else
      (let [{:model/keys [provider-id output] :as result}
            (model/invoke! ports resolved-profile token {:model/effect-id id :model/input input})
            reply (when (and provider-id output) (response/codex-response provider-id output))
            pending (retained-id result)]
        (cond
          reply reply
          pending (effect-error 409 "model_request_already_claimed" pending)
          (= :conflict (:anomaly/type result)) (response/error 409 "model_request_already_claimed")
          (#{:unavailable :fault :timeout} (:anomaly/type result)) (response/error 503 "model_authority_unavailable")
          (= :unknown-outcome (:effect/state result))
          (effect-error 502 "model_outcome_unknown" id)
          (= :failed (:effect/state result))
          (effect-error 403 "model_request_refused" id)
          :else (response/error 403 "model_request_refused"))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} responses! [ports prepare! profile {:keys [headers body]} max-body-bytes]
  (let [token (request/credential (get headers "authorization"))
        media (get headers "content-type")]
    (cond
      (nil? token) (response/error 401 "model_authentication_required")
      (not (and (string? media) (re-matches #"(?i)application/json(?:;\s*charset=utf-8)?" media)))
      (response/error 415 "model_json_required")
      :else
      (let [text (when body (json/read-utf8 body max-body-bytes))
            input (when (string? text) (request/provider-input profile (json/decode text)))]
        (cond
          (= :ai.miniforge.worker-model-http.json/too-large text) (response/error 413 "model_request_too_large")
          (or (nil? input) (> (count input) (:model/max-input-chars profile 0)))
          (response/error 400 "unsupported_model_request")
          :else (dispatch! ports prepare! profile token input))))))

(comment ::responses-route)
