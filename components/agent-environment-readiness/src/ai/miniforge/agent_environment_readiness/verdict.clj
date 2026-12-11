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
(ns ai.miniforge.agent-environment-readiness.verdict
  "The judge's evidence and its verdict. Evidence is one read of the
   environment, the result of each check the judge ran, and the requester's
   command exit code, if it exited. A verdict names where ready Services are
   reached by cluster DNS name, never by host port."
  (:require
   [ai.miniforge.agent-environment-readiness.observed :as observed]
   [ai.miniforge.agent-environment-readiness.schema :as schema]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} CheckResult
  "What the judge saw running one check: a status, a connection, an exit
   code, its timeout running out, or a process it started that outlived
   it, which is never a timeout."
  [:or
   [:map {:closed true} [:result/check simple-keyword?] [:result/status schema/HttpStatus]]
   [:map {:closed true} [:result/check simple-keyword?] [:result/connected? :boolean]]
   [:map {:closed true} [:result/check simple-keyword?] [:result/exit-code :int]]
   [:map {:closed true} [:result/check simple-keyword?] [:result/timed-out? [:= true]]]
   [:map {:closed true} [:result/check simple-keyword?] [:result/timed-out? [:= false]] [:result/escaped? [:= true]]]])

(def ^{:stratum 0} Step
  "One condition the judge checked on one subject. A failed step names the
   reason it gives and what it saw, such as a pod's waiting reason."
  [:map {:closed true}
   [:step/name :qualified-keyword]
   [:step/outcome [:enum :outcome/applied :outcome/failed]]
   [:step/reason {:optional true} :qualified-keyword]
   [:step/causes {:optional true} [:set schema/NonBlank]]])

(def ^{:stratum 0} EndpointRef
  [:map {:closed true}
   [:endpoint/service schema/DnsLabel]
   [:endpoint/dns schema/ClusterDns]
   [:endpoint/port schema/Port]
   [:environment/uid schema/NonBlank]])

(defn- ^{:stratum 0} one-result-per-check?
  [{:evidence/keys [results]}]
  (= (count results) (count (set (map :result/check results)))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Evidence
  [:and
   [:map {:closed true}
    [:evidence/observed observed/ObservedState]
    [:evidence/results [:vector CheckResult]]
    [:evidence/command-exit-code [:maybe :int]]]
   [:fn one-result-per-check?]])

(def ^{:stratum 1} Verdict
  [:map {:closed true}
   [:readiness/ready? :boolean]
   [:readiness/reason [:maybe :qualified-keyword]]
   [:readiness/exit-code schema/ExitCode]
   [:readiness/steps [:vector Step]]
   [:readiness/endpoints [:vector EndpointRef]]])

;------------------------------------------------------------------------------ Rich Comment
(comment
  (require '[malli.core :as m])
  (m/validate CheckResult {:result/check :api :result/status 200})
  :rcf)
