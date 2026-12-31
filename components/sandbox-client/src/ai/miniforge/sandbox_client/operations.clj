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
(ns ai.miniforge.sandbox-client.operations
  "Negotiated operations with the enrolled local Sandbox service."
  (:require
   [ai.miniforge.sandbox-client.completion :as completion]
   [ai.miniforge.sandbox-lifecycle.interface.activity :as activity]
   [ai.miniforge.sandbox-lifecycle.interface.catalog :as catalog]
   [ai.miniforge.sandbox-lifecycle.interface.discovery :as discovery]
   [ai.miniforge.sandbox-lifecycle.interface.inventory :as inventory]
   [ai.miniforge.sandbox-lifecycle.interface.page :as page]
   [ai.miniforge.sandbox-lifecycle.interface.plan :as plan]
   [ai.miniforge.sandbox-lifecycle.interface.polling :as poll]
   [ai.miniforge.sandbox-lifecycle.interface.verification :as verification])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} exchange! [{:keys [send! sign! enrollment path limit]} command receive!]
  (let [request (sign! enrollment path (Instant/now) limit command)]
    (when (.isInterrupted (Thread/currentThread)) (throw (InterruptedException.)))
    (when request
      ;; Nil means no transmission. Once sent, an absent or malformed
      ;; response leaves the mutation outcome unknown.
      (try
        (let [reply (send! request)]
          (when (.isInterrupted (Thread/currentThread)) (throw (InterruptedException.)))
          (if (and (map? reply) (not (sorted? reply)) (not (record? reply))
                   (= #{:status :body} (set (keys reply))) (int? (:status reply))
                   (bytes? (:body reply)) (<= (alength ^bytes (:body reply)) limit))
            (receive! reply)
            :lost))
        (catch InterruptedException e (throw e))
        (catch Exception _
          (when (.isInterrupted (Thread/currentThread)) (throw (InterruptedException.)))
          :lost)))))

(defn- ^{:stratum 0} accepted [status limit data]
  (if-let [ref (poll/reference status limit data)]
    (if (= 202 status)
      {:outcome :accepted :value ref}
      {:outcome (if (= 422 status) :failed :uncertain) :operation-id (parse-uuid (ref "operationId"))})
    {:outcome (if (= 422 status) :failed :uncertain)}))

(defn- ^{:stratum 0} snapshot [{:keys [limit] :as settings} fetch! id data]
  (if-let [view (poll/snapshot id "1.0" limit data)]
    (let [recovery {:operation-id id :cursor (view "cursor") :position (view "position")}]
      (case (view "state")
        ("admitted" "provisioning" "seeding" "verifying") {:outcome :pending :value view}
        ("failed" "cancelled") (assoc recovery :outcome :failed)
        "refused" {:outcome :refused}
        "ready" (if (and (view "environmentId")
                         (case (view "action")
                           "create" (= verification/create-length (view "position"))
                           ("reset" "clone") (= verification/action-length (view "position"))
                           false))
                  (completion/verify! settings fetch! id view data)
                  (assoc recovery :outcome :uncertain))
        (assoc recovery :outcome :uncertain)))
    {:outcome :unavailable}))

(defn- ^{:stratum 0} events [tenant id after status limit data]
  (let [scope {"version" "1.0" "tenantId" tenant "operationId" (str id)}]
    (if-let [body (when (= 200 status) (page/decode scope after limit data))]
      {:outcome :read :value body}
      (if (or (= 200 status)
              (when-let [expiry (poll/expired id "1.0" limit data)]
                (< (inc after) (expiry "oldestAvailable"))))
        {:outcome :resync :operation-id id}
        {:outcome :unavailable}))))

(defn- ^{:stratum 0} review [{:keys [limit profiles]} [_ key raw] status body]
  (if-let [value (when (= 200 status) (plan/decode key raw profiles limit body))]
    {:outcome :read :value value}
    {:outcome (if (= 422 status) :failed :uncertain)}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} interpret [{:keys [limit pins] :as settings} [verb id _ after :as command] {:keys [status body]}]
  (cond
    (#{400 413 415} status) {:outcome :invalid}
    (= 401 status) {:outcome :unauthenticated}
    (= 403 status) {:outcome :refused}
    (= 404 status) {:outcome :missing}
    (= 409 status) {:outcome :conflict}
    (and (= :catalog verb) (= 200 status))
    (if-let [value (catalog/decode limit body)] {:outcome :read :value value} {:outcome :unavailable})
    (#{:create :reset :clone} verb) (accepted status limit body)
    (and (= :status verb) (= 200 status))
    (snapshot settings #(exchange! settings % identity) id (aclone ^bytes body))
    (and (= :events verb) (#{200 410} status)) (events (:tenant pins) id (or after 0) status limit body)
    (and (= 200 status) (= :activity verb))
    (if-let [value (activity/decode id (nth command 2 nil) limit body)] {:outcome :read :value value} {:outcome :unavailable})
    (and (= 200 status) (#{:list :inspect} verb))
    (if-let [value (inventory/decode command limit body)] {:outcome :read :value value} {:outcome :unavailable})
    (= :plan verb) (review settings command status body)
    :else {:outcome :unavailable}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} invoke! [client command request]
  ;; A read can outlive the profile that provisioned the environment.
  (let [{:keys [pins limit profile] :as settings} (if (#{:capabilities :status :events :catalog :list :inspect :activity} (first request))
                                                    (dissoc client :profile)
                                                    client)
        {:keys [status body]} (exchange! settings [:capabilities] identity)
        offer (when (= 200 status) (discovery/negotiate pins (first request) profile limit body))]
    (cond
      (= 401 status) {:outcome :unauthenticated}
      (= 403 status) {:outcome :refused}
      (nil? offer) {:outcome :unavailable}
      (and (= :plan (first request)) (empty? (get offer "isolationProfiles"))) {:outcome :unavailable}
      (= [:capabilities] request) {:outcome :read :value offer}
      :else
      (let [chosen (if profile [(name profile)] (get offer "isolationProfiles"))
            frozen (if (= :plan (first request)) request command)
            result (exchange! settings request (partial interpret (assoc settings :profiles chosen) frozen))]
        (case result
          nil {:outcome :unavailable}
          :lost {:outcome (if (#{:create :plan :reset :clone} (first request)) :uncertain :unavailable)}
          result)))))
