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
(ns ai.miniforge.sandbox-http.registered-listener
  "API surface class 1. Serve the enrolled local operator on its installed socket."
  (:require
   [ai.miniforge.sandbox-http.host :as host]
   [ai.miniforge.sandbox-http.response :as response]
   [ai.miniforge.sandbox-http.session-registry :as registry])
  (:import (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} current! [{:keys [^ReentrantLock fence] :as ports}]
  (when (and (instance? ReentrantLock fence) (not (.isHeldByCurrentThread fence)) (.tryLock fence))
    (try
      (let [{:keys [owner current?] :as installation} (registry/installation! ports)]
        (when (and installation (true? (current? owner))) installation))
      (finally (.unlock fence)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} serve!
  "After separate enrollment, supply the protected registry, authorized
   routes, independently qualified profiles and current authority check.
   Use [] when no profile is qualified. Protect the root through shutdown.
   Use the same lock for changes and delivery. Call outside that lock on
   the listener thread. Drain through state! before replacing the service."
  [ports controls]
  (when (and (response/plain? ports) (response/plain? controls)
             (fn? (:clock ports)) (fn? (:current? ports))
             (= :isolation/shared-kernel (get-in ports [:approved :profile]))
             (vector? (:profiles ports)) (#{[] [:isolation/shared-kernel]} (:profiles ports)))
    (let [{:keys [endpoint limit timeout-ms]} (current! ports)
          settings (select-keys controls [:ready! :state! :poll-ms :shutdown-ms :backlog])]
      (when endpoint
        (host/serve! (assoc settings :endpoint endpoint :fence (:fence ports)
                            :installation! #(registry/installation! ports)
                            :request-limit limit :response-limit limit :timeout-ms timeout-ms))))))

(comment (serve! {} {}))
