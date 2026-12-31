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
(ns ai.miniforge.sandbox.plan-fixtures
  (:require
   [ai.miniforge.sandbox-definition.interface :as definition]
   [ai.miniforge.sandbox-lifecycle.interface :as lifecycle]
   [ai.miniforge.sandbox.service-fixtures :as fx]
   [ai.miniforge.sandbox.worker-fixtures :as w]
   [cheshire.core :as json]
   [clojure.java.io :as io])
  (:import (java.security MessageDigest)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} entry [kind version text]
  (let [content (.getBytes ^String text "UTF-8")]
    {:kind kind :version version :content content
     :sha256 (format "%064x" (BigInteger. 1 (.digest (MessageDigest/getInstance "SHA-256") content)))}))

(def ^{:stratum 0} profile
  {:capabilities {:capabilities/provider :provider/kubernetes
                  :capabilities/isolation #{:isolation/shared-kernel}
                  :capabilities/max-limits {:limits/cpu-millicores 2000 :limits/memory-mib 2048
                                            :limits/ephemeral-storage-mib 4096}}
   :policy-revision 1 :verified-isolation #{:isolation/shared-kernel}
   :egress :none :service-graph? true :preview? false :access :private})

(def ^{:stratum 0} sample (slurp (io/resource "config/sandbox-definition/orders.edn")))

(def ^{:stratum 0} limits {:bytes 2048 :depth 8 :lifetime-seconds 3600})

(def ^{:stratum 0} command
  (let [args {"project" (str (get-in fx/context [:targets :project :id]))
              "definition" "example/orders" "definitionVersion" "1.0.0"}
        body (json/generate-string {"version" "1.0" "arguments" args})]
    (assoc fx/command :mutation (lifecycle/decode-mutation "/v1/plans" ["resolve"] 2048 (.getBytes ^String body "UTF-8")))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} catalog
  {:example/orders-api-v1 (entry :artifact "1" "api")
   :example/orders-db-v1 (entry :artifact "1" "db")
   :example/read-overdue-order (entry :check "1" "read")
   :example/overdue-order (assoc (entry :profile "1" "overdue")
                                 :generator :example/generator :schema :example/schema)
   :example/generator (entry :generator "1.0.0" "generator")
   :example/schema (entry :schema "1" "schema")})

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} settings [root]
  (let [resolved (definition/resolve-plan limits sample catalog profile)
        context (-> fx/context
                    (assoc :snapshot (fx/permissions [:sandbox/discover :sandbox/read :sandbox/plan :sandbox/use]))
                    (assoc-in [:targets :plan :plan-digest] (:digest resolved)))]
    {:target (random-uuid) :context context :policy-revision 1 :db (w/storage root "plans")
     :project-name "Examples" :source-revision "sample-v1"
     :limits limits :text sample :catalog catalog :profile profile}))
