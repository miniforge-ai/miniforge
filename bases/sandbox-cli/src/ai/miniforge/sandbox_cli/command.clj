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
(ns ai.miniforge.sandbox-cli.command
  "API surface class 2. Translate explicit local arguments to the first-party
   request vector. Feed mutation bytes directly to the common signed client."
  (:import (java.io InputStream)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} verbs
  {"doctor" :doctor "capabilities" :capabilities "catalog" :catalog "inspect" :inspect "activity" :activity
   "list" :list "status" :status "events" :events "plan" :plan "create" :create "cancel" :cancel
   "clone" :clone "reset" :reset "destroy" :destroy "exec" :exec "write-file" :write-file
   "preview" :preview "revoke-preview" :revoke-preview})

(defn- ^{:stratum 0} operation-id [v]
  (when-let [id (and v (parse-uuid v))]
    (when (= (str id) v) id)))

(defn- ^{:stratum 0} reference [v]
  (when (and v (re-matches #"\A[A-Za-z0-9_-]{1,256}\z" v)) v))

(defn- ^{:stratum 0} mutation [prefix [flag token :as args] ^InputStream input limit]
  (when (and prefix (= 2 (count args)) (= "--key" flag)
             (re-matches #"\A[A-Za-z0-9_-]{1,128}\z" token))
    (let [payload (.readNBytes input (int (inc limit)))]
      (when (<= 1 (alength payload) limit)
        (conj prefix token payload)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} known? [verb] (contains? verbs verb))

(defn- ^{:stratum 1} page [prefix [flag cursor :as args]]
  (when prefix
    (case (count args)
      0 prefix
      2 (when (and (= "--cursor" flag) (reference cursor)) (conj prefix cursor))
      nil)))

(defn- ^{:stratum 1} events [id [flag cursor after n :as args]]
  (case (count args)
    0 [:events id]
    4 (when (and (= "--cursor" flag) (reference cursor) (= "--after" after)
                 (re-matches #"0|[1-9][0-9]{0,15}" n))
        (let [position (parse-long n)]
          (when (<= position 9007199254740991) [:events id cursor position])))
    nil))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} read-command [args input limit]
  (when (and (vector? args) (<= 1 (count args) 6) (every? string? args)
             (instance? InputStream input) (pos-int? limit) (< limit Integer/MAX_VALUE))
    (let [[name arg & more] args
          verb (verbs name)
          env (when (reference arg) [verb arg])]
      (case verb
        (:doctor :capabilities :catalog) (when (= 1 (count args)) [verb])
        :list (page [verb] (rest args))
        :inspect (when-not (seq more) env)
        :activity (page env more)
        (:events :status :cancel)
        (when-let [id (operation-id arg)]
          (case verb
            :events (events id more)
            :status (when-not (seq more) [verb id])
            :cancel (mutation [verb id] more input limit)))
        (:plan :create) (mutation [verb] (rest args) input limit)
        (:clone :reset :destroy :exec :write-file :preview :revoke-preview)
        (mutation env more input limit)
        nil))))

(comment (read-command ["catalog"] System/in 1024))
