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
(ns ai.miniforge.sandbox-http.orders-shape
  "API surface class 1. Closed requests and results for the local orders driver."
  (:require
   [ai.miniforge.sandbox-http.response :as response])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} digest? [s]
  (and (string? s) (some? (re-matches #"[a-f0-9]{64}" s))))

(defn- ^{:stratum 0} safe-integer? [n]
  ;; The Python fixture accepts only integers exactly representable by a JSON double.
  (let [largest-safe 9007199254740991]
    (and (int? n) (<= (- largest-safe) n largest-safe))))

(defn- ^{:stratum 0} due? [s]
  ;; Bound the input before parsing, allowing extended years and nanosecond precision.
  (let [max-timestamp-length 40]
    (and (string? s) (<= (count s) max-timestamp-length) (= s (str (Instant/parse s))))))

(defn- ^{:stratum 0} fields? [body keys-set]
  (and (response/plain? body) (= (count keys-set) (count body)) (= keys-set (set (keys body)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} seed? [{:keys [orders customers fingerprint] :as data}]
  (and (fields? data #{:fingerprint :customers :orders}) (digest? fingerprint)
       (vector? customers) (vector? orders) (= (count customers) (count orders))
       (or (empty? orders)
           (and (= 1 (count orders))
                (fields? (first customers) #{:id :name}) (= [{:id 1 :name "Example"}] customers)
                (let [{:keys [id customer paid due] :as item} (first orders)]
                  (and (fields? item #{:id :customer :paid :due}) (safe-integer? id)
                       (= 1 customer) (false? paid) (due? due)))))))

(defn- ^{:stratum 1} joined [item]
  (when (fields? item #{"order" "customer" "due"})
    (let [{:strs [order customer due]} item]
      (when (and (safe-integer? order) (= "Example" customer) (due? due))
        {:order order :customer customer :due due}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} body [config action args]
  (when (response/plain? args)
    (let [revision (:revision args)]
      (case action
        :seed (when (seed? args) (merge args (select-keys config [:tenant :environment])))
        :read (when (and (fields? args #{:challenge}) (uuid? (:challenge args))) args)
        :pay (when (and (fields? args #{:order :revision}) (safe-integer? (:order args))
                        (pos-int? revision) (safe-integer? (inc' revision))) args)
        :reset (when (and (fields? args #{:revision}) (pos-int? revision) (safe-integer? (inc' revision))) args)
        nil))))

(defn ^{:stratum 2} answer [config action request result]
  (let [revision (get result "revision")]
    (when (and (pos-int? revision) (safe-integer? revision))
      (if (= :read action)
        (let [ids (assoc (select-keys config [:tenant :environment]) :challenge (:challenge request))
              orders (get result "orders")]
          (when (and (fields? result #{"tenant" "environment" "challenge" "revision" "orders"})
                     (every? (fn [[k v]] (= (str v) (get result (name k)))) ids)
                     (vector? orders) (<= (count orders) 1))
            (let [rows (mapv joined orders)]
              (when (every? some? rows) (assoc ids :revision revision :orders rows)))))
        (when (and (= {"revision" revision} result) (= revision (inc (:revision request 0))))
          {:revision revision})))))
