;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.control-plane.boundary.full-stop-fence
  "Signal local admission immediately. Only a recorded request may touch durable authority."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.boundary.full-stop :as authority]
            [ai.miniforge.control-plane.boundary.full-stop-request :as request]
            [ai.miniforge.control-plane.full-stop-failure :as failure]
            [ai.miniforge.execution-grant.interface :as grant]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} stop-request [{:keys [workflow/owner intervention/id authorization/evidence]} at]
  {:workflow-run/id (:workflow/id owner)
   :workflow/identity-digest (:workflow/identity-digest owner)
   :intervention/id id
   :authority/stopped-at at
   :authority/reason (get-in evidence [:action :action/justification])})

(defn- ^{:stratum 0} attempt! [operation]
  (try+ (operation)
        (catch InterruptedException _
          (.interrupt (Thread/currentThread))
          :fence/interrupted)
        (catch failure/nonfatal? _ :fence/unconfirmed)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} local! [{:keys [fence-local!]} {:workflow/keys [id identity-digest]}]
  (if fence-local!
    (attempt! #(fence-local! id identity-digest))
    :fence/unbound))

(defn- ^{:stratum 1} durable! [{:keys [root]} clock recorded]
  (cond
    (not= :recorded (get-in recorded [:audit/request :audit/status])) :fence/audit-unavailable
    (nil? root) :fence/unbound
    :else (attempt! #(grant/full-stop-identified-run-authority! root (stop-request recorded (clock))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} fence! [host current-stream! bindings action]
  (anomaly/let-ok [verified (authority/authorize! host action)]
    (let [owner (:workflow/owner verified)
          binding (get bindings owner)
          local (local! binding owner)
          recorded (request/record-authorized! current-stream! verified)]
      (assoc recorded :fence/local local :fence/durable (durable! binding (:clock host) recorded)))))

(comment ::fence-observations-are-not-provider-confirmation)
