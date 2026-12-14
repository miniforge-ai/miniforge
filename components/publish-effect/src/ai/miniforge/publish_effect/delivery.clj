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
   What is already known of the write decides first: it may have been
   applied, or left open by a process that died. Only a write that the
   service did not apply is sent, under the key it always had."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.publish-effect.attempts :as attempts]
   [ai.miniforge.publish-effect.messages :as msg]
   [ai.miniforge.publish-effect.outcome :as outcome]
   [ai.miniforge.publish-effect.sending :as sending]
   [ai.miniforge.publish-effect.turn :as turn]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} settled
  "`latest`, the last attempt at `operation`, with its outcome known, nil when
   there is none, or an anomaly when nobody can say."
  [effects service {:operation/keys [key earlier?] :as operation} latest]
  (cond
    (some? latest) (attempts/settle! effects service operation latest)
    earlier?       (anomaly/anomaly :not-found (msg/t :operation/record-missing) {:operation/key key})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} deliver-once!
  "Deliver `operation`, given the records of the attempts `made` so far."
  [effects service operation made]
  (or (when (seq made) (outcome/other-write operation (peek made)))
      (let [attempt (settled effects service operation (peek made))]
        (if (anomaly/anomaly? attempt)
          (outcome/unresolved operation (:anomaly/message attempt))
          (or (outcome/known operation attempt)
              (sending/send! effects service operation (some? attempt)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} deliver!
  "Have `service` apply `operation` once; see the interface."
  [{:keys [directory] :as effects} service {:operation/keys [key] :as operation}]
  (let [deliver-alone! #(anomaly/let-ok [made (attempts/history effects operation)]
                          (deliver-once! effects service operation made))
        ended          (turn/with-turn directory key deliver-alone!)]
    (if (anomaly/anomaly? ended)
      (outcome/unresolved operation (:anomaly/message ended))
      ended)))

(comment
  (deliver! {} {} {:operation/key (random-uuid)}))
