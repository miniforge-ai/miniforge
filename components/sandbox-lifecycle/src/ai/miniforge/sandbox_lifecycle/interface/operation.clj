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
(ns ai.miniforge.sandbox-lifecycle.interface.operation
  "API surface class 1 (internal domain boundary). Trusted EDN service ports.
   Decode versioned class 2 Sandbox observations before writing. Keep one
   gate per file ledger for the trusted standalone service.
   Use Semaphore(Integer/MAX_VALUE) and drain permanently before maintenance."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.messages.interface :as messages]
   [ai.miniforge.sandbox-lifecycle.interface :as lifecycle]
   [ai.miniforge.sandbox-lifecycle.progress :as progress]
   [ai.miniforge.sandbox-lifecycle.projection :as display]
   [ai.miniforge.sandbox-lifecycle.recording :as audit]
   [ai.miniforge.sandbox-lifecycle.replay :as replay]
   [ai.miniforge.sandbox-lifecycle.service :as service]
   [ai.miniforge.sandbox-lifecycle.start :as start]
   [ai.miniforge.sandbox-lifecycle.window :as window]
   [malli.core :as m])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} translate
  (messages/create-translator "config/sandbox-lifecycle/messages/system.edn" :sandbox-lifecycle/messages))

(def ^{:private true :stratum 0} Id
  [:and :string [:re #"\A[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}\z"]])

(defn ^{:stratum 0} read!
  "Supply :snapshot or {:cursor token}, with nil for the initial page.
   Hold the current authorization read lock through delivery. Rebuild the
   context on every request. Authorize scope, items and complete response.
   For an allocated target, approve {:action :sandbox/discover :environmentId id}
   explicitly to include its ID in the snapshot."
  [ports context request allowed?]
  (if (fn? allowed?)
    (service/fetch! ports context request allowed?)
    :forbidden))

(defn- ^{:stratum 0} admitted [custody context request allowed? requested-at]
  (let [state (assoc (window/open (:stream context)) :revision 1)
        view {:action "create" :state "admitted" :requestedAt requested-at :changedAt requested-at}]
    (cond
      (not= :snapshot request)
      (replay/page custody context state (:cursor request) allowed? (:response-limit request))
      (display/valid? view) (replay/snapshot custody context state view allowed?)
      :else :unavailable)))

(defn ^{:stratum 0} before-launch?
  "Under the service fence confirm the signed, intact two-event prefix.
   Only the worker owning this operation can interpret it as unsent."
  [ports facts now]
  (and (instance? Instant now) (start/valid? facts)
       (= {:ledger/revision 2} (progress/provision! ports facts (:request facts) now :before-launch))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} read-create!
  "Use only a confirmed, authorized admission under the same service fence.
   Supply :snapshot or {:cursor token :response-limit bytes}. Only a pinned
   journal reporting absence can supply a position-zero view."
  [ports context request allowed? {:keys [operation-id requested-at]}]
  (if (and (uuid? operation-id) (= (str operation-id) (get-in context [:stream "operationId"])))
    (let [result (read! ports context request allowed?)]
      (if (= :missing result)
        (admitted (:custody ports) context request allowed? requested-at)
        result))
    :forbidden))

(defn ^{:stratum 1} start-create!
  "Record the first authorized request under the transition fence.
   Supply immutable admission facts, a unique event UUID retained across
   retries and trusted recording time. Supply the original admission
   instant when available. A first write cannot predate admission. A retry
   uses the recorded observation. Never use this result to authorize dispatch."
  ([ports facts now] (start-create! ports facts nil now))
  ([ports facts admitted now]
   (if (and (instance? Instant now) (start/valid? facts)
            (or (nil? admitted) (instance? Instant admitted)))
     (start/create! ports facts admitted now)
     (anomaly/anomaly :invalid-input (translate :invalid) {}))))

(defn ^{:stratum 1} record-provision-allow!
  "Only after durable confirmation of the standalone allow envelope for
   this operation. Hold the service fence. Supply original admission facts,
   a stable opaque attempt UUID and trusted time. Never pass a credential."
  [ports facts attempt now]
  (if (and (instance? Instant now) (uuid? attempt) (start/valid? facts))
    (progress/provision! ports facts attempt now :decision)
    (anomaly/anomaly :invalid-input (translate :invalid) {})))

(defn ^{:stratum 1} begin-provision!
  "Record or confirm the transition after the matching allow observation.
   Supply original admission facts, the fixed provider attempt UUID
   and current service time. A receipt never permits dispatch or retry."
  [ports facts attempt now]
  (if (and (instance? Instant now) (uuid? attempt) (start/valid? facts))
    (progress/provision! ports facts attempt now :transition)
    (anomaly/anomaly :invalid-input (translate :invalid) {})))

(defn ^{:stratum 1} progress-create!
  "Record an authorized create transition with the original admission facts.
   Supply the expected operation revision and a stable event, attempt and time.
   Include the target from allocation onward. Retry only the latest exact step.
   Serialize with all writes and authority changes. A receipt does not authorize
   dispatch or establish readiness."
  [ports facts step]
  (if (and (start/valid? facts) (progress/valid? step))
    (progress/create! ports facts step)
    (anomaly/anomaly :invalid-input (translate :invalid) {})))

(defn ^{:stratum 1} append!
  "Record an authorized v1 observation at the position chosen by the service.
   Match expected to independently supplied operation and lease facts. Keep
   the authorization and transition lock through the entire write."
  [ports expected limit data projection]
  (anomaly/let-ok [event (lifecycle/decode-bound-event "1.0" limit expected data)
                   stream (select-keys event ["version" "tenantId" "operationId"])]
    (if (and (display/valid? projection) (:action projection))
      (service/change! ports stream #(audit/save! %1 %2 stream %3 event projection))
      (anomaly/anomaly :invalid-input (translate :invalid) {}))))

(defn ^{:stratum 1} expire!
  "Use trusted service time and hold state from the same protected update."
  [ports stream now controls]
  (if (and (instance? Instant now) (map? stream) (not (sorted? stream)) (not (record? stream))
           (m/validate [:map {:closed true} ["version" [:= "1.0"]] ["tenantId" Id] ["operationId" Id]] stream))
    (service/change! ports stream #(audit/expire! %1 %2 stream %3 now controls))
    (anomaly/anomaly :invalid-input (translate :invalid) {})))
