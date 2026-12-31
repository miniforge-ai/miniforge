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
(ns ai.miniforge.sandbox-http.worker-callbacks
  "Preserve fatal causes across the effect boundary until ownership unwinds."
  (:require
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.sandbox-admission.interface :as admission]
   [ai.miniforge.sandbox-http.handoff :as handoff]
   [ai.miniforge.sandbox-lifecycle.interface.cancellation :as cancel]
   [ai.miniforge.sandbox-lifecycle.interface.operation :as operation]
   [slingshot.slingshot :refer [throw+ try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} inspect! [config id initial launch? check!]
  (handoff/under-fence! (:fence config) #(handoff/inspect! config id initial launch? check!)))

(defn- ^{:stratum 0} capture! [failure callback & args]
  (try+
    (apply callback args)
    (catch Object _
      (let [error (:throwable &throw-context)]
        (when-let [cause (cleanup/fatal-cause error)]
          (vreset! failure cause)
          (when (instance? InterruptedException cause)
            (Thread/interrupted)
            (throw (java.util.concurrent.ExecutionException. ^Throwable cause))))
        (throw+)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} recover-owned! [{:keys [ports journal fence]} locator probe!]
  (let [failure (volatile! nil)
        before? (fn [facts]
                  (handoff/under-fence! fence #(operation/before-launch? journal facts ((:clock ports)))))]
    (try
      (admission/recover-worker! ports locator (:expected journal)
                                 (partial capture! failure before?) (partial capture! failure probe!))
      (finally (when-let [cause @failure] (throw cause))))))

(defn ^{:stratum 1} commit! [{:keys [ports start! observe!] :as config} id initial prepared]
  (let [failure (volatile! nil)
        inspect (partial capture! failure (partial inspect! config id initial))
        launch! (fn [proposal]
                  (when (= :clear (cancel/state! config id))
                    (start! (:grant-id prepared) proposal)))
        start (partial capture! failure launch!)
        observe (partial capture! failure observe!)]
    (try
      (admission/commit-provision! ports prepared {:journal (:expected (:journal config)) :facts (:facts initial)}
                                   (partial inspect false) (partial inspect true) start observe)
      (finally (when-let [cause @failure] (throw cause))))))

(comment (recover-owned! {} {} identity))
