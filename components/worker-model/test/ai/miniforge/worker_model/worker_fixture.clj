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
(ns ai.miniforge.worker-model.worker-fixture
  "Admit a fake worker through the actual lease and worker lifecycle."
  (:require
   [ai.miniforge.agent-environment.interface :as environment]
   [ai.miniforge.agent-worker.interface :as worker]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.execution-grant.interface :as grant])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} issue [acting class scope ^Instant now]
  (grant/issue {:principal (str (:acting/principal-id acting)) :effect-class class
                :scope scope :constraints {:constraint/max-count 1}
                :expires-at (.plusSeconds now 120)}
               now))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} admitted [acting run-id task-id ^Instant now]
  (let [tenant (:acting/tenant-id acting)
        digest (apply str (repeat 64 "a"))
        provision (issue acting :effect/provision {:environment/tenant-id tenant
                                                   :environment/run-id run-id} now)
        runtime (environment/create-controller
                 {:provider (environment/fake-provider {})
                  :ledger (environment/memory-ledger) :clock (constantly now)
                  :emit! (constantly nil) :persist! (constantly nil)
                  :current-grant (constantly provision)})
        acquired (environment/acquire! runtime acting provision
                                       {:environment/contract-version environment/contract-version
                                        :environment/tenant-id tenant :environment/principal-id (:acting/principal-id acting)
                                        :environment/run-id run-id :environment/task-id task-id
                                        :environment/template-hash digest :environment/policy-hash digest
                                        :environment/isolation :isolation/shared-kernel
                                        :environment/limits {:limits/cpu-millicores 500 :limits/memory-mib 512
                                                             :limits/ephemeral-storage-mib 1024}
                                        :environment/expires-at (.plusSeconds now 60)})
        lease (:environment/lease acquired)
        spend (issue acting :effect/spend {:worker/tenant-id tenant :worker/run-id run-id
                                           :worker/task-id task-id} now)
        config {:config/worker :worker/codex :config/workdir "/work"}
        binding (worker/bind acting lease spend config 1)
        controller (worker/create-controller {:workers {:worker/codex (worker/fake-worker)}
                                              :environment runtime :clock (constantly now)})
        session (worker/start! controller acting spend lease
                               {:submission/binding binding :submission/config config
                                :submission/prompt "Fictional worker context"})]
    (when (anomaly/anomaly? session)
      (throw (ex-info "Could not start worker fixture" {:reason (anomaly/subtype session)})))
    {:lease lease :binding (:session/binding session)}))

(comment ::admitted-native-worker-fixture)
