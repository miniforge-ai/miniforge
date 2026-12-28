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
(ns stratum.server
  "Use the pinned public functions in the offline process. No file paths enter the parser."
  (:require [stratum.wire :as wire]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} location [idx {:keys [row col code]}]
  [(str idx) (str row) (str col) code])

(defn- ^{:stratum 0} inspect-one [{:keys [fix lint]} fix? idx body]
  (let [label (str idx)
        result (if fix? (fix body label) {:findings (lint body label)})]
    (wire/check! (or (seq (:findings result))
                     (if fix? (string? (:source result)) (sequential? (:findings result))))
                 :stratum/invalid-result)
    (assoc result :source (get result :source body))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} inspect [tool [fix? contents]]
  (let [results (mapv (partial inspect-one tool fix?) (range) contents)
        locations (fn [idx result] (map (partial location idx) (:findings result)))
        issues (into [] cat (map-indexed locations results))
        fixed (when fix? (mapv :source results))]
    [(if (seq issues) 1 0) issues fixed]))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} respond! [socket tool]
  (let [request (wire/request! (wire/receive! socket))]
    (wire/send! socket :reply (inspect tool request))))
