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
(ns ai.miniforge.sandbox-lifecycle.inspection-schema
  "Input checks for inspection and the five fenced N5 commands."
  (:require
   [ai.miniforge.sandbox-lifecycle.command :as command]
   [clojure.string :as str]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} plain? [value]
  (and (map? value) (not (sorted? value)) (not (record? value))))

(def ^{:stratum 0} lease?
  (m/validator
   [:map {:closed true}
    [:lease/tenant-id :uuid] [:lease/run-id :uuid] [:lease/task-id :uuid]
    [:lease/environment-uid [:and :string [:fn (complement str/blank?)]]]
    [:lease/generation [:int {:min 1 :max 9007199254740991}]]]))

(def ^{:private true :stratum 0} actions
  {"reset" :sandbox/reset "clone" :sandbox/clone "exec" :sandbox/exec
   "write-file" :sandbox/write-file "preview" :sandbox/preview})

(defn ^{:stratum 0} action-path [request]
  (when (string? (:path request))
    (re-matches #"\A/v1/environments/([0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12})/actions/([a-z-]{1,16})\z" (:path request))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} resolve-action [id request]
  (when (and (string? id) (plain? request) (= 3 (count request)) (string? (:path request))
             (string? (:key request)) (re-matches #"\A[A-Za-z0-9_-]{1,128}\z" (:key request)))
    (let [[_ target verb] (action-path request)
          body (:body request)]
      (when (and (= id target) (actions verb) (plain? body) (plain? (get body "arguments"))
                 ((command/validators verb) body))
        (actions verb)))))

(defn ^{:stratum 1} checked-row [id actor row]
  (when (and (string? id) (plain? actor) (plain? row))
    (let [{:keys [object revision lease lease-id]} row
          {:keys [principal snapshot]} actor]
      (when (and (plain? object) (plain? principal) (plain? snapshot)
                 (uuid? (:id object)) (= id (str (:id object))) (= :sandbox/environment (:kind object))
                 (uuid? (:project object)) (uuid? (:principal/id principal))
                 (uuid? (:tenant object)) (= (:tenant object) (:tenant snapshot) (:principal/tenant-id principal))
                 (nat-int? revision) (<= revision 9007199254740991))
        (if (and (uuid? (:session actor)) (string? lease-id)
                 (re-matches #"\A[A-Za-z0-9_-]{1,256}\z" lease-id)
                 (plain? lease) (lease? lease))
          row
          (dissoc row :lease))))))
