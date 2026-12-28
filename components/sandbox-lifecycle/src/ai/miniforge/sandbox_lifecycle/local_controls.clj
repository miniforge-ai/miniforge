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
(ns ai.miniforge.sandbox-lifecycle.local-controls
  "Match real-local orders to the pinned controls and independent observation order."
  (:require
   [ai.miniforge.sandbox-lifecycle.report :as report]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.io IOException)
   (java.nio.charset StandardCharsets)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} revision
  "SHA-256 of the exact reviewed local orders inventory, including phase boundaries."
  "ced4e77fce5d0cad2e8feae51f70dd5beb37cf71c961bbf7201fdd6fb5e95623")

(defn- ^{:stratum 0} ordered? [rank resolved order]
  (and (vector? order) (= (count rank) (count order)) (every? string? order)
       (= (set order) (set (keys resolved)))
       (apply <= (map #(rank (select-keys (:row (get resolved %)) [:scope :check :expected :source])) order))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:private true :stratum 1} manifest
  "Read one byte past the pinned file size to reject trailing data before parsing."
  (delay
    (let [size 8094
          path "config/sandbox-lifecycle/local-orders.edn"]
      (when-let [resource (io/resource path)]
        (with-open [in (io/input-stream resource)]
          (let [data (.readNBytes in (inc size))]
            (when (= revision (report/digest data))
              (edn/read-string (String. ^bytes data StandardCharsets/UTF_8)))))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} matches? [{:keys [run inventory resolved]} order complete?]
  (try+
    ;; The generic receipt verifier has already matched every row and reference.
    (when-let [profile @manifest]
      (let [rank (into {} (for [[index [_ cases]] (map-indexed vector (:phases profile))
                                [scope id source expected] cases]
                            [{:scope scope :check id :source source :expected expected} index]))]
        (and (= (:target profile) (:target run)) (= revision (:inventory-revision run))
             (= (set inventory) (set (keys rank)))
             (or (not complete?) (ordered? rank resolved order)))))
    (catch IOException _ false)))
