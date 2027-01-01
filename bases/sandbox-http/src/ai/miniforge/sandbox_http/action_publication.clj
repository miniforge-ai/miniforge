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
(ns ai.miniforge.sandbox-http.action-publication
  "API surface class 1. Deliver a verified receipt to the current local operator."
  (:require
   [ai.miniforge.sandbox-client.interface.installation :as installation]
   [ai.miniforge.sandbox-http.session-registry :as registry]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} publish!
  "Publish only an independently verified result under the original
   registration, service target and operator. Require current authority
   to disclose the full receipt before calling. The operator directory
   must remain protected for the entire call."
  [{:keys [current?] :as ports} sid owner target receipt]
  (let [live? (fn [record] (and (= sid (:session record)) (true? (current? record))))
        local (when (and (uuid? sid) (uuid? target) (fn? current?))
                (registry/installation! (assoc ports :current? live? :routes {})))]
    (when (and local (= owner (:owner local)) (= (str target) (get-in local [:pins :target]))
               (true? ((:current? local) owner)))
      (installation/record-result! local (assoc receipt :pins (:pins local))))))

(comment (publish! {} nil nil nil nil))
