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
(ns ai.miniforge.sandbox-admin.answers
  "The page a service answer leads to: the view it fills, the operation it
   started, or why there is neither."
  (:require
   [ai.miniforge.sandbox-admin.client :as client]
   [ai.miniforge.sandbox-admin.view.problem :as view]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} problem->status
  {:problem/invalid 400 :problem/signed-out 401 :problem/forbidden 403 :problem/session-changed 403 :problem/other-caller 403 :problem/withdrawn 404 :problem/not-found 404 :problem/conflict 409
   :problem/unsatisfied 422 :problem/incompatible 502})

(defn- ^{:stratum 0} follow [{:keys [operationId]}] {:status 303 :headers {"Location" (str "/operations/" operationId)}})

(def ^{:private true :stratum 0} unsettled
  "Problems that leave it unknown whether a request was accepted, so that it
   and its key are kept. A refusal is one: the service may refuse before it
   looks the key up, and a reloaded page looks like a first send."
  #{:problem/offline :problem/unavailable :problem/incompatible :problem/signed-out :problem/session-changed
    :problem/forbidden :problem/withdrawn :problem/not-found})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} problem
  ([context kind] (problem context kind nil))
  ([context kind retry]
   {:status (get problem->status kind 503) :body (view/problem context kind (when (unsettled kind) retry))}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} shown [context answer render]
  (if-let [kind (client/problem answer)]
    (problem context kind)
    {:status 200 :body (render context answer)}))

(defn ^{:stratum 2} submitted
  "What a sent form leads to: `(accept answer)`, by default the operation it
   started. When it did not work, the operation the service recorded for it, if
   any, and a way to repeat it when its outcome is unknown."
  ([context answer action form] (submitted context answer action form follow))
  ([context answer action form accept]
   (if-let [kind (client/problem answer)]
     (problem (assoc context :recorded (:operationId answer)) kind {:action action :fields (dissoc form :csrf)})
     (accept answer))))
