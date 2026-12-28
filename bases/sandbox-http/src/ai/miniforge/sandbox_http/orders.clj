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
(ns ai.miniforge.sandbox-http.orders
  "API surface class 1. Send one request through the trusted lease owner.
   Consume the API surface class 2 JSON protocol of the private v1 orders fixture."
  (:require
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.sandbox-http.orders-shape :as shape]
   [ai.miniforge.sandbox-http.response :as response]
   [cheshire.core :as json]
   [cheshire.factory :as factory]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]])
  (:import (java.io StringReader)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} strict
  (factory/make-json-factory {:strict-duplicate-detection true :allow-unquoted-control-chars false}))

(def ^{:private true :stratum 0} fixture-command
  "Contact only the private API. Allow its three-second backend timeout plus two seconds for transport."
  ["nc" "-w" "5" "127.0.0.1" "8080"])

(def ^{:private true :stratum 0} max-exec-ms
  "Bound one provider call to fifteen seconds, including setup and the fixture exchange."
  15000)

(def ^{:private true :stratum 0} body-limit
  "Match the fixture's 8 KiB limit. Only printable ASCII is accepted, so one character is one byte."
  8192)

(defn- ^{:stratum 0} withhold [t]
  (let [cause (cleanup/fatal-cause t)]
    (cond
      (instance? Error cause) (throw cause)
      (instance? InterruptedException cause) (.interrupt (Thread/currentThread)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} command [{:keys [proof timeout-ms]} action body]
  (let [payload (json/generate-string (assoc body :proof proof))]
    {:exec/argv fixture-command
     :exec/timeout-ms timeout-ms
     :exec/stdin (str "POST /" (name action) " HTTP/1.0\r\nHost: localhost\r\nContent-Length: "
                      (alength (.getBytes ^String payload "UTF-8")) "\r\nConnection: close\r\n\r\n" payload)}))

(defn- ^{:stratum 1} response-body [{:exec/keys [exit stdout stderr] :as result}]
  ;; Allow one extra KiB for the fixed status line and bounded fixture headers.
  (when (and (response/plain? result) (= #{:exec/exit :exec/stdout :exec/stderr} (set (keys result)))
             (= 0 exit) (= "" stderr) (string? stdout) (<= (count stdout) (+ body-limit 1024)))
    (let [[head text] (str/split stdout #"\r\n\r\n" 2)
          [_ size] (re-matches
                    #"HTTP/1\.0 200 OK\r\nServer: [ -~]{1,128}\r\nDate: [ -~]{1,128}\r\nContent-Type: application/json\r\nContent-Length: ([1-9][0-9]{0,3})"
                    head)
          ;; The largest response has an object, an orders array and a single row.
          max-containers 3]
      (when (and size text (<= (count text) body-limit) (= (parse-long size) (count text))
                 (re-matches #"[ -~]+" text) (<= (count (re-seq #"[{\[]" text)) max-containers))
        text))))

(defn- ^{:stratum 1} decode [text]
  (binding [factory/*json-factory* strict]
    (with-open [reader (StringReader. text)]
      (let [values (take 2 (json/parsed-seq reader false))]
        (when (= 1 (count values)) (first values))))))

(defn- ^{:stratum 1} validated-input [config action args]
  (let [{:keys [proof tenant environment timeout-ms exec!]} (when (response/plain? config) config)]
    (when (and (shape/digest? proof) (uuid? tenant) (uuid? environment)
               (pos-int? timeout-ms) (<= timeout-ms max-exec-ms) (fn? exec!))
      (shape/body config action args))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} request!
  "Supply a private credential and a trusted one-shot exec! bound to the
   active lease. Authorize and enforce the outer deadline before each call.
   For :seed supply the revalidated fingerprint and synthetic rows, for
   :read a fresh challenge, for :pay an order and revision, and for :reset
   a revision. Nil means unconfirmed. Reconcile before any further write."
  [config action args]
  (try+
    (when-let [request (validated-input config action args)]
      (let [call (command config action request)
            thread (Thread/currentThread)
            result (when-not (.isInterrupted thread) ((:exec! config) call))
            reply (some-> result response-body decode)]
        (when-not (.isInterrupted thread)
          (shape/answer config action request reply))))
    (catch Object _ (withhold (:throwable &throw-context)))))
