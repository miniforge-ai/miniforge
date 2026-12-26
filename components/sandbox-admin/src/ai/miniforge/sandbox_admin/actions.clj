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
(ns ai.miniforge.sandbox-admin.actions
  "Turning a submitted form into the one v1 request it stands for."
  (:require
   [ai.miniforge.sandbox-admin.client :as client]
   [ai.miniforge.sandbox-admin.request :as request]
   [ai.miniforge.sandbox-admin.schema :as schema]
   [malli.util :as mu]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} Key [:map [:key [:re #"\A[A-Za-z0-9_-]{1,128}\z"]]])

(defn- ^{:stratum 0} invalid [] {:problem :problem/invalid})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} plan! [session form]
  (if-let [{:keys [key] :as f} (request/accepted (mu/merge Key [:map [:project schema/Reference] [:definition [:string {:min 1}]]
                                                               [:definitionVersion [:string {:min 1}]]]) form)]
    (client/plan! session key (dissoc f :key))
    (invalid)))

(defn ^{:stratum 1} create! [session form]
  (if-let [{:keys [key] :as f} (request/accepted (mu/merge Key [:map [:planRef schema/Reference] [:planDigest schema/Digest]]) form)]
    (client/create! session key (dissoc f :key))
    (invalid)))
