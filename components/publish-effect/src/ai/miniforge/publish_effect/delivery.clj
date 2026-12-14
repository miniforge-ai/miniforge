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
(ns ai.miniforge.publish-effect.delivery
  "One write to a service that knows a write by its key, made at most once.
   After a first attempt the service is asked what became of the key before
   anything is sent, and again when a later attempt does not go through."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.publish-effect.attempts :as attempts]
   [ai.miniforge.publish-effect.messages :as msg]
   [ai.miniforge.publish-effect.outcome :as outcome]
   [ai.miniforge.publish-effect.sending :as sending]
   [ai.miniforge.publish-effect.turn :as turn]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} deliver-again!
  "Deliver `operation` after `latest`, its last attempt so far. An earlier
   attempt may arrive as late as this one is under way, and may be why it was
   stopped."
  [effects service operation latest]
  (or (outcome/other-write operation latest)
      (outcome/known operation latest)
      (attempts/ask! effects service operation latest)
      (let [{:operation/keys [status error] :as sent} (sending/send! effects service operation)]
        (or (when (= :refused status)
              (attempts/ask! effects service operation nil error))
            sent))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} deliver-alone!
  "Deliver `operation` while no other delivery of its key is under way.
   Returns its outcome, or an anomaly when nobody can say what became of an
   earlier attempt."
  [effects service {:operation/keys [key earlier?] :as operation}]
  (anomaly/let-ok [latest (attempts/latest effects operation)]
    (cond
      latest   (deliver-again! effects service operation latest)
      earlier? (anomaly/anomaly :not-found (msg/t :operation/record-missing) {:operation/key key})
      :else    (sending/send! effects service operation))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} deliver!
  "Have `service` apply `operation` once; see the interface."
  [{:keys [directory] :as effects} service {:operation/keys [key] :as operation}]
  (let [ended (turn/with-turn directory key #(deliver-alone! effects service operation))]
    (if (anomaly/anomaly? ended)
      (outcome/unresolved operation (:anomaly/message ended))
      ended)))

(comment
  (deliver! {} {} {:operation/key (random-uuid)}))
