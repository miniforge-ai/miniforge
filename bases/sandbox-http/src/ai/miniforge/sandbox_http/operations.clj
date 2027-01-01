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
(ns ai.miniforge.sandbox-http.operations
  "API surface class 1. Authenticated standalone creates and authorized replay."
  (:require
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.sandbox-admission.interface :as admission]
   [ai.miniforge.sandbox-http.response :as response]
   [ai.miniforge.sandbox-lifecycle.interface.operation :as operation]
   [slingshot.slingshot :refer [throw+ try+]])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} fields? [m names]
  (and (response/plain? m) (= names (set (keys m)))))

(defn- ^{:stratum 0} enrolled? [{:keys [context owner]} {:keys [principal caller tenant]}]
  (let [identity (:principal context)]
    (and (uuid? principal) (= principal (:principal/id identity))
         (= identity (:identity/principal owner))
         (= :human (:principal/kind identity))
         (string? caller) (= caller (:caller context) (:identity/caller owner))
         (uuid? tenant) (= tenant (:principal/tenant-id identity) (get-in owner [:identity/tenant :tenant/id])))))

(defn- ^{:stratum 0} policy-ready? [{:keys [checker snapshot principal]} revision project]
  ;; Probe the active mapping before any key or ID lookup. Discovery grants no operation access.
  (and (map? project) (fn? checker) (pos-int? revision) (= revision (:mapping-revision snapshot))
       (#{:allow :deny} (checker snapshot principal :sandbox/discover project))))

(defn- ^{:stratum 0} visible-reference? [allow? {:keys [tenant id]}]
  (and (true? (allow? {"version" "1.0" "tenantId" (str tenant) "operationId" (str id)}))
       (true? (allow? {"operationId" (str id) "operationUrl" (str "/v1/operations/" id)}))))

(defn- ^{:stratum 0} check-access [checker reference? snapshot principal action target]
  (let [decision (checker snapshot principal action target)
        operation? (and (= :sandbox/read action) (= :sandbox/operation (:kind target)))]
    (cond
      (= :indeterminate decision) (throw+ {:type ::unavailable})
      ;; Check visibility before admission distinguishes a retry from a conflict.
      (and (= :allow decision) reference? operation? (not (reference? target))) :deny
      :else decision)))

(defn- ^{:stratum 0} observe! [{:keys [db context journal clock]} request id reference?]
  (let [{:keys [facts requested-at]} (admission/create-observation! db context request id)
        recorded (when (= id (:operation facts))
                   (operation/start-create! journal facts (some-> requested-at Instant/parse) (clock)))]
    (cond
      (not (pos-int? (:ledger/revision recorded))) {:status 503}
      (reference? {:tenant (:tenant facts) :id id}) {:status 202 :operation-id id}
      :else {:status 404})))

(defn- ^{:stratum 0} binding-for [{:keys [context epoch]} op]
  (let [{:keys [caller principal session snapshot]} context]
    {:stream {"tenantId" (str (:principal/tenant-id principal)) "version" "1.0" "operationId" op}
     :principal (:principal/id principal) :caller caller
     :authorization (hash/content-hash [:sandbox/local epoch session (:revision snapshot) (:mapping-revision snapshot)])}))

(defn- ^{:stratum 0} reply [result path allow?]
  (cond
    (#{:forbidden :missing} result) {:status 404}
    (= :invalid result) {:status 400}
    (:expired result)
    (if-let [body (response/expired-body path (:expired result))]
      (if (true? (allow? body)) {:status 410 :projection body} {:status 404})
      {:status 503})
    (map? result) {:status 200 :projection result}
    :else {:status 503}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} valid-create? [{:keys [body] :as mutation}]
  (and (fields? mutation #{:path :key :body})
       (fields? body #{"version" "arguments"})
       (fields? (get body "arguments") #{"planRef" "planDigest"})))

(defn- ^{:stratum 1} create! [{:keys [db context] :as ports} {:keys [key body]} reference?]
  (let [request {:key key :version (get body "version")
                 :plan-ref (get-in body ["arguments" "planRef"])
                 :plan-digest (get-in body ["arguments" "planDigest"])}
        result (admission/accept-create! db (assoc context :requested-at ((:clock ports))) request)
        id (:operation-id result)]
    (cond
      (uuid? id) (observe! ports request id reference?)
      (= :not-found (:anomaly/type result)) {:status 404}
      (= :conflict (:anomaly/type result)) {:status 409}
      :else {:status 503})))

(defn- ^{:stratum 1} replay! [{:keys [db context journal allow?] :as ports} {:keys [path cursor response-limit]}]
  (let [[_ op events] (re-matches #"/v1/operations/([0-9a-f-]{36})(/events)?" path)
        id (some-> op parse-uuid)
        scope (binding-for ports op)
        query (if events (cond-> {:cursor cursor} response-limit (assoc :response-limit response-limit)) :snapshot)
        ;; Expiry is an internal marker. Authorize its complete wire body in reply.
        visible? (fn [item]
                   (or (and events (fields? item #{:expired}) (pos-int? (:expired item)))
                       (allow? item)))]
    (cond
      (and cursor (not events)) {:status 400}
      (not (and id (= op (str id)))) {:status 404}
      (not (true? (allow? (:stream scope)))) {:status 404}
      :else
      (let [view (admission/create-view! db context id)
            other (when (and (= :not-found view) (fn? (:read-action! ports))) ((:read-action! ports) id))]
        (cond
          (= id other) (reply (operation/read! journal scope query visible?) path allow?)
          (= :unavailable other) {:status 503}
          (= :not-found view) {:status 404}
          (= id (:operation-id view))
          (reply (operation/read-create! journal scope query visible? view) path allow?)
          :else {:status 503})))))

(defn- ^{:stratum 1} valid-read? [read]
  (let [fields (dissoc read :response-limit)]
    (and (or (not (contains? read :response-limit))
             (and (.endsWith ^String (:path read) "/events") (pos-int? (:response-limit read))))
         (or (fields? fields #{:path :version})
             (and (fields? fields #{:path :version :cursor}) (string? (:cursor fields)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} perform!
  "Accept only enrolled commands for the pinned caller and tenant. Serialize transitions
   and hold authority stable through delivery. Pin :epoch and the active :policy-revision.
   Keep :policy-project after plan withdrawal. Only the transport sets the byte limit.
   Check scope, items, replies and {:action :sandbox/discover :environmentId id} with :allow?.
   No result permits launch."
  [ports command]
  (let [{:keys [epoch allow? clock policy-revision context]} (when (response/plain? ports) ports)
        project (get ports :policy-project (get-in context [:targets :project]))
        {:keys [principal read mutation]} (when (response/plain? command) command)
        reference? (partial visible-reference? allow?)]
    (try+
      (cond
        (not (and principal (enrolled? ports command))) {:status 401}
        (not (and (fn? allow?) (fn? clock) (string? epoch) (re-matches #"[A-Za-z0-9_-]{1,256}" epoch))) {:status 503}
        (not (policy-ready? context policy-revision project)) {:status 503}
        (not= 4 (count command)) {:status 400}
        (and (response/plain? mutation) (= "/v1/environments" (:path mutation)))
        (if (valid-create? mutation)
          (create! (update-in ports [:context :checker] #(partial check-access % reference?)) mutation reference?)
          {:status 400})
        (and (response/plain? read) (string? (:path read)) (= "1.0" (:version read)))
        (if (valid-read? read)
          (replay! (update-in ports [:context :checker] #(partial check-access % nil)) read)
          {:status 400})
        :else {:status 404})
      (catch [:type ::unavailable] _ {:status 503}))))

(comment (perform! {} {}))
