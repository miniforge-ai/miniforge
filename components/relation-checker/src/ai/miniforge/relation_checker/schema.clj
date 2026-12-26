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
(ns ai.miniforge.relation-checker.schema
  "Closed inputs from the trusted policy publisher, identity adapter and resource store."
  (:require
   [ai.miniforge.tenancy.interface :as tenancy]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} actions
  {:sandbox/project #{:sandbox/discover :sandbox/create}
   :sandbox/definition #{:sandbox/read :sandbox/plan}
   :sandbox/dataset #{:sandbox/read :sandbox/use}
   :sandbox/environment #{:sandbox/read :sandbox/logs :sandbox/reset :sandbox/clone :sandbox/exec
                          :sandbox/read-file :sandbox/write-file :sandbox/artifacts :sandbox/preview
                          :sandbox/revoke-preview :sandbox/destroy}
   :sandbox/operation #{:sandbox/read :sandbox/cancel}})

(def ^{:stratum 0} Pin [:tuple qualified-keyword? pos-int?])

(def ^{:stratum 0} Label [:and :string [:fn (complement str/blank?)]])

(def ^{:stratum 0} Subject [:tuple [:enum :tenant :agent-instance :service] :uuid])

(def ^{:stratum 0} Limits
  [:map {:closed true} [:depth pos-int?] [:fan-out pos-int?] [:work pos-int?]])

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Kind (into [:enum] (keys actions)))

(def ^{:stratum 1} Binding
  [:map {:closed true} [:project :uuid] [:object {:optional true} :uuid] [:set Pin]])

(def ^{:stratum 1} Snapshot
  [:map {:closed true}
   [:tenant :uuid]
   [:mapping-revision pos-int?]
   [:revision pos-int?]
   [:controllers [:map-of :uuid :uuid]]
   [:assignments [:map-of Subject [:set [:tuple Label Label]]]]])

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} Policy
  [:map {:closed true}
   [:revision pos-int?]
   [:limits Limits]
   [:sets [:map-of Pin
           [:map {:closed true}
            [:kind Kind]
            [:includes [:set Pin]]
            [:allow [:set :keyword]]
            [:own [:set :keyword]]
            [:deny [:set :keyword]]]]]
   [:bindings [:map-of [:tuple :uuid Label Label] [:vector {:min 1} Binding]]]])

(def ^{:stratum 2} Query
  [:tuple Snapshot tenancy/Principal :keyword
   [:map {:closed true}
    [:kind Kind]
    [:tenant :uuid]
    [:project :uuid]
    [:id :uuid]
    [:creator {:optional true} Subject]]])
