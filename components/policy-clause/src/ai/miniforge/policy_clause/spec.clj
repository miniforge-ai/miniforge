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
(ns ai.miniforge.policy-clause.spec
  "Ariadne §13.1 clause and transformation vocabulary."
  (:import [java.time Instant]
           [java.util Date]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Reference [:re #"(?i)\A(?!unknown\z)[a-z0-9][a-z0-9._:@/-]*\z"])

(def ^{:stratum 0} Moment [:fn #(or (instance? Instant %) (= Date (class %)))])

(def ^{:stratum 0} Region [:enum :eu :us :uk :ca :au :jp :in :sg :ch])

(def ^{:stratum 0} TrustZone [:enum :local :tenant :related :external])

(def ^{:stratum 0} TrainingUse [:enum :forbidden :permitted])

(def ^{:stratum 0} Retention [:or [:= :zero] [:map {:closed true} [:days pos-int?]]])

(def ^{:stratum 0} Operation [:enum :read :derive :export])

(def ^{:stratum 0} Purpose
  [:enum :service-delivery :analysis :training :cross-customer-analytics :embedding :marketing])

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Authority
  [:tuple [:enum :tenant :license :organization :subject :platform :rights-holder] Reference])

(def ^{:stratum 1} Validity
  [:or
   [:map {:closed true} [:valid-until :nil]]
   [:map {:closed true} [:valid-until Moment] [:on-expiry [:enum :release :deny]]]])

(def ^{:stratum 1} Relaxation
  [:or
   [:map {:closed true} [:mode [:enum :none :policy-transform :automatic-release]]]
   [:map {:closed true} [:mode [:= :approval-workflow]] [:workflow-ref Reference]]
   [:map {:closed true} [:mode [:= :quorum]] [:workflow-ref Reference] [:required pos-int?]]])

(def ^{:stratum 1} DestinationConstraints
  [:map {:closed true}
   [:trust-zones [:set {:min 1} TrustZone]]
   [:regions {:optional true} [:set {:min 1} Region]]
   [:recipients {:optional true} [:set {:min 1} Reference]]
   [:tenant-boundaries {:optional true} [:set {:min 1} Reference]]
   [:max-retention {:optional true} Retention]
   [:training-use {:optional true} TrainingUse]])

(def ^{:stratum 1} Processor
  [:map {:closed true}
   [:recipient Reference]
   [:tenant-boundary Reference]
   [:region Region]
   [:trust-zone TrustZone]
   [:retention Retention]
   [:training-use TrainingUse]])

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} PolicyClause
  [:and
   [:map {:closed true}
    [:authority Authority]
    [:allowed-operations [:set Operation]]
    [:allowed-purposes [:set Purpose]]
    [:destination-constraints DestinationConstraints]
    [:validity Validity]
    [:relaxation Relaxation]]
   [:fn #(or (not= :automatic-release (-> % :relaxation :mode)) (= :release (-> % :validity :on-expiry)))]])

(def ^{:stratum 2} PolicyTransform
  [:map {:closed true}
   [:transform-id Reference]
   [:authority Authority]
   [:input-clause-match [:map-of {:min 1} simple-keyword? Reference]]
   [:consume-clauses [:set {:min 1} simple-keyword?]]
   [:emit-clauses [:set simple-keyword?]]
   [:capability-versions [:set {:min 1} Reference]]
   [:proof-ref Reference]])

(comment
  PolicyClause)
