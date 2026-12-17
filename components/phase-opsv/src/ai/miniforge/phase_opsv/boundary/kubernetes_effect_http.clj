;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-effect-http
  "One bounded native request; uncertain responses never trigger a retry."
  (:require [ai.miniforge.phase-opsv.boundary.bounded-io :as io]
            [ai.miniforge.phase-opsv.boundary.http-transport :as http]
            [ai.miniforge.phase-opsv.boundary.kubernetes-http :as kubernetes]
            [ai.miniforge.phase-opsv.boundary.kubernetes-response :as response]
            [ai.miniforge.phase-opsv.kubernetes-effect-binding :as binding]
            [cheshire.core :as json]
            [slingshot.slingshot :refer [try+]])
  (:import [java.util.concurrent TimeoutException]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} bounded-settings [settings record]
  (let [duration (get-in record [:effect/proposal :opsv/experiment :opsv/duration-ms])]
    (update settings :kubernetes/timeout-ms min duration)))

(defn ^{:stratum 0} request-options [settings record]
  (let [payload (binding/request record)
        options (kubernetes/request-options settings (:path payload) nil)]
    (-> options
        (assoc :method (:method payload) :body (json/generate-string (:body payload)))
        (assoc-in [:headers "Content-Type"] (:media-type payload)))))

(defn- ^{:stratum 0} submission-allowed? [remaining]
  (and (not (.isInterrupted (Thread/currentThread))) (pos? remaining)))

(defn ^{:stratum 0} observe!
  "Observe and dispose of the owned transport under the original deadline."
  [settings {::keys [until pending]} accepted-statuses]
  (let [operation (partial response/observe! settings until pending accepted-statuses)
        observed (io/owned-result! operation (partial http/release! pending))]
    (when-not (pos? (io/remaining-ms until)) (throw (TimeoutException.)))
    observed))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} prepare
  "Build the exact request and start one deadline. Does not submit it."
  [settings record]
  (let [bounded (bounded-settings settings record)
        until (io/deadline (:kubernetes/timeout-ms bounded))]
    {::until until ::options (request-options bounded record)}))

(defn ^{:stratum 1} start!
  "Submit once without waiting for a response, or return nil before submission.
   The caller owns the returned transport until observe! disposes of it."
  [{::keys [until options]}]
  (let [remaining (io/remaining-ms until)]
    (when (submission-allowed? remaining)
      {::until until
       ::pending (http/start! (assoc options :timeout (min remaining (:timeout options))))})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} launch!
  "Refuse preparation failures. Once start! is entered, an exception cannot prove non-submission."
  [settings record]
  (let [prepared (try+ (prepare settings record)
                   (catch InterruptedException _ (.interrupt (Thread/currentThread)) nil)
                   (catch Exception _ nil))]
    (some-> prepared start!)))

(defn ^{:stratum 2} send! [settings record accepted-statuses report refused]
  (if-let [submitted (start! (prepare settings record))]
    (report record (observe! settings submitted accepted-statuses))
    (refused)))

(comment ::shared-owned-future-deadline-byte-limit-strict-json-and-no-redirect-client)
