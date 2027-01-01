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
(ns ai.miniforge.sandbox-client.completion
  "Choose the replay from trusted admission before displaying a ready result."
  (:require
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.sandbox-lifecycle.interface.discovery :as discovery]
   [ai.miniforge.sandbox-lifecycle.interface.page :as page]
   [ai.miniforge.sandbox-lifecycle.interface.polling :as poll]
   [ai.miniforge.sandbox-lifecycle.interface.verification :as verification]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} read-page! [{:keys [pins profile limit]} fetch! id cursor]
  (let [{:keys [status body] :as reply} (fetch! [:capabilities])]
    (cond
      (not= 200 status) reply
      (discovery/negotiate pins :events profile limit body)
      (fetch! (cond-> [:events id] cursor (conj cursor)))
      :else nil)))

(defn- ^{:stratum 0} refusal [id after limit {:keys [status body]}]
  (case status
    200 {:outcome :resync :operation-id id}
    410 (let [expired (poll/expired id "1.0" limit body)]
          (if (and expired (< (inc after) (expired "oldestAvailable")))
            {:outcome :resync :operation-id id}
            {:outcome :uncertain :operation-id id}))
    401 {:outcome :unauthenticated}
    403 {:outcome :refused}
    404 {:outcome :missing}
    {:outcome :uncertain :operation-id id}))

(defn- ^{:stratum 0} advance [scope limit length {:keys [after seen frames cursor ids]} {:keys [status body]}]
  (let [data (when (= 200 status) (aclone ^bytes body))
        {:strs [events nextCursor]} (page/decode scope after limit data)
        through (+ after (count events))
        distinct-ids (into ids (map #(get % "eventId")) events)]
    (when (and (seq events) (= through (count distinct-ids))
               (<= through length) (not (contains? seen nextCursor)))
      {:after through :seen (conj seen nextCursor) :ids distinct-ids
       :frames (conj frames {:cursor cursor :body data}) :cursor nextCursor})))

(defn- ^{:stratum 0} admitted! [{:keys [pins action-receipt!]} id view]
  (let [receipt (try
                  (when (fn? action-receipt!) (action-receipt! pins id))
                  (catch Exception error
                    (when-let [fatal (cleanup/fatal-cause error)] (cleanup/propagate! fatal))
                    nil))]
    (when (.isInterrupted (Thread/currentThread)) (throw (InterruptedException.)))
    (when (and (map? receipt) (not (record? receipt)) (not (sorted? receipt))
               (= pins (:pins receipt)) (= id (:operation receipt))
               (get view "environmentId")
               (= (case (:action receipt)
                    :sandbox/create ["create" verification/create-length]
                    :sandbox/reset ["reset" verification/action-length]
                    :sandbox/clone ["clone" verification/action-length]
                    nil)
                  [(get view "action") (get view "position")]))
      receipt)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} collect! [{:keys [pins limit] :as settings} fetch! id length]
  (let [scope {"version" "1.0" "tenantId" (:tenant pins) "operationId" (str id)}]
    (loop [state {:after 0 :frames [] :seen #{} :ids #{} :cursor nil}]
      (let [reply (read-page! settings fetch! id (:cursor state))
            step (advance scope limit length state reply)]
        (cond
          (nil? step) (refusal id (:after state) limit reply)
          (= length (:after step)) (:frames step)
          :else (recur step))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} verify! [{:keys [limit pins] :as settings} fetch! id view snapshot recovery]
  (if-let [receipt (admitted! settings id view)]
    (let [create? (= :sandbox/create (:action receipt))
          length (if create? verification/create-length verification/action-length)
          history (collect! settings fetch! id length)
          tenant (parse-uuid (:tenant pins))]
      (cond
        (map? history) history
        create? (if (verification/confirmed? tenant id limit snapshot history)
                  {:outcome :verified :value view}
                  {:outcome :uncertain :operation-id id})
        :else (case (verification/action-result tenant id limit snapshot history receipt)
                :verified {:outcome :verified :value view}
                :unproven (assoc recovery :outcome :uncertain)
                {:outcome :uncertain :operation-id id})))
    (assoc recovery :outcome :uncertain)))
