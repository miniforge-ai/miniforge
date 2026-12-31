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
(ns ai.miniforge.sandbox-http.catalog
  "API surface class 1. Local catalog under the current authority lock."
  (:require
   [ai.miniforge.sandbox-http.response :as response]
   [ai.miniforge.sandbox-lifecycle.interface.catalog :as catalog]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} bound-row? [tenant row]
  (and (response/plain? row) (= tenant (:tenant row))
       (every? uuid? (map row [:project :definition :dataset]))
       (= (str (:project row)) (get-in row [:summary "project" "id"]))))

(defn- ^{:stratum 0} catalog-read? [command]
  (and (response/plain? command) (= 4 (count command))
       (uuid? (:tenant command)) (uuid? (:principal command)) (string? (:caller command))
       (or (= {:path "/v1/definitions"} (:read command))
           (= {:path "/v1/definitions" :version "1.0"} (:read command)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} visible [command decide! result row]
  (if (bound-row? (:tenant command) row)
    (case (decide! command row)
      :allow (conj result (:summary row))
      :deny result
      (reduced nil))
    (reduced nil)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} list!
  "Register only for catalog. Supply the trusted tenant inventory and
   a fresh object decision under the same lock through delivery. Check
   project discovery, definition and dataset visibility for each row.
   Return :deny to hide, :allow to show and nil for unavailable authority."
  [inventory! decide! command]
  (let [valid? (catalog-read? command)
        rows (when (and valid? (fn? inventory!) (fn? decide!)) (inventory! (:tenant command)))
        items (when (vector? rows) (reduce (partial visible command decide!) [] rows))
        page (catalog/checked {"definitions" items})]
    (cond
      (not valid?) {:status 400}
      page {:status 200 :projection page}
      :else {:status 503})))

(comment (list! nil nil {}))
