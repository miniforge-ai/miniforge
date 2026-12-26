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
(ns ai.miniforge.sandbox-lifecycle.fence
  "Match a decoded fenced intent against the current protected environment."
  (:require
   [ai.miniforge.sandbox-lifecycle.command :as command]
   [ai.miniforge.sandbox-lifecycle.inspection :as inspection]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} plain? [v]
  (and (map? v) (not (record? v)) (not (sorted? v))))

(def ^{:private true :stratum 0} actions
  {"reset" :sandbox/reset "clone" :sandbox/clone "exec" :sandbox/exec
   "write-file" :sandbox/write-file "preview" :sandbox/preview})

(defn- ^{:stratum 0} check-action [action {:keys [checker snapshot principal]} row]
  (try+
    (checker snapshot principal action (:object row))
    (catch java.io.IOException _ :indeterminate)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} matches? [row body]
  (and (= (:revision row) (get body "expectedRevision"))
       (= (:lease-id row) (get body "leaseId"))
       (plain? (:lease row))
       (= (get-in row [:lease :lease/generation]) (get body "leaseGeneration"))))

(defn- ^{:stratum 1} resolve-action [id request]
  (when (and (string? id) (plain? request) (= 3 (count request)) (string? (:path request))
             (string? (:key request)) (re-matches #"\A[A-Za-z0-9_-]{1,128}\z" (:key request)))
    (let [[_ target verb] (re-matches #"\A/v1/environments/([0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12})/actions/([a-z-]{1,16})\z" (:path request))
          body (:body request)]
      (when (and (= id target) (actions verb) (plain? body) (plain? (get body "arguments"))
                 ((command/validators verb) body))
        (actions verb)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} check-fence [id actor row request]
  (if-let [action (resolve-action id request)]
    (case (inspection/permission id actor row)
      :allow (case (check-action action actor row)
               :allow (if (matches? row (:body request)) (inspection/binding-status actor row) :conflict)
               :deny :forbidden
               :unavailable)
      :indeterminate :unavailable
      :not-found)
    :invalid))
