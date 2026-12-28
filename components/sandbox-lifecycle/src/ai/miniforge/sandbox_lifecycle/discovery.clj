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
(ns ai.miniforge.sandbox-lifecycle.discovery
  "Check the local offer before selecting API and stream version 1.0."
  (:require
   [ai.miniforge.sandbox-lifecycle.document :as document]
   [clojure.string :as str]
   [malli.core :as m]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} commands
  #{:catalog :list :inspect :activity :status :events :plan :create :cancel :reset :clone
    :exec :write-file :preview :revoke-preview :destroy})

(def ^{:private true :stratum 0} profiles #{:isolation/shared-kernel :isolation/dedicated-kernel})

(defn- ^{:stratum 0} choices [shape]
  [:and [:vector shape] [:fn #(= (count %) (count (set %)))]])

;------------------------------------------------------------------------------ Layer 1

(def ^{:private true :stratum 1} valid?
  (let [ref [:and :string [:re #"\A[A-Za-z0-9_-]{1,256}\z"]]
        label [:and [:string {:max 256}] [:fn #(not (str/blank? %))] [:re #"\A[^\p{C}\p{Zl}\p{Zp}]+\z"]]
        named [:map {:closed true} ["id" ref] ["name" label]]
        versions (choices [:and :string [:re #"\A[0-9]+\.[0-9]+\z"]])]
    (m/validator
     [:map {:closed true}
      ["target" (conj named ["mode" [:= "local"]])] ["tenant" named] ["operator" named]
      ["apiVersion" [:= "1.0"]] ["sandboxEventVersions" versions]
      ["operations" (choices (into [:enum] (map name commands)))]
      ["isolationProfiles" (choices (into [:enum] (map name profiles)))]])))

(defn- ^{:stratum 1} selected? [offer pins command profile]
  (and (= pins {:target (get-in offer ["target" "id"]) :tenant (get-in offer ["tenant" "id"])
                :operator (get-in offer ["operator" "id"])})
       (some #{"1.0"} (offer "sandboxEventVersions"))
       (or (= command :capabilities)
           (and (commands command) (some #{(name command)} (offer "operations"))))
       (or (nil? profile)
           (and (profiles profile) (some #{(name profile)} (offer "isolationProfiles"))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} select-offer [pins command profile data]
  ;; Root, three named objects and three lists. Do not expand command/event bounds.
  (try+
    (let [offer (document/read-object data 7)]
      (when (and (valid? offer) (selected? offer pins command profile)) offer))
    (catch Exception _ nil)))
