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
(ns ai.miniforge.sandbox-data.dispatch-test
  (:require
   [ai.miniforge.agent-environment.interface :as environment]
   [ai.miniforge.sandbox-data.interface :as data]
   [ai.miniforge.sandbox-data.interface.dispatch :as dispatch]
   [ai.miniforge.sandbox-data.placement-test :as fixture]
   [clojure.test :refer [deftest is]]
   [malli.core :as m])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} admission []
  (let [input (assoc-in (fixture/installation) [:target :policy-revision] 7)
        time (Instant/parse "2026-01-01T00:00:00Z")
        scope {:environment/tenant-id (random-uuid) :environment/task-id (random-uuid) :environment/run-id (random-uuid)}
        basis {:scope scope :operation-id (random-uuid) :correlation (random-uuid)
               :request {:plan-ref "orders" :key "one" :version "1.0" :plan-digest (:digest (data/local-orders input))}}
        approval {:admission basis :principal (random-uuid) :target (random-uuid) :policy :allow
                  :admitted-at time :expires-at (.plusSeconds time 900)
                  :policy-revision 7 :policy-hash (apply str (repeat 64 "a"))}]
    [basis approval input time]))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} recheck-original-approval-and-expiry
  (let [[basis approval input now] (admission)
        check #(dispatch/resolve-orders basis % input now)]
    (doseq [bad [nil {} (sorted-map "bad" true) (assoc approval :policy :deny)
                 (dissoc approval :admitted-at) (assoc approval :policy-revision 8)
                 (assoc approval :policy-hash "invalid") (assoc approval :secret "bad")
                 (assoc approval :admitted-at (.plusSeconds now 1))
                 (assoc approval :expires-at now)]]
      (is (nil? (check bad))))
    (doseq [path [[:operation-id] [:correlation] [:scope :environment/task-id]
                  [:scope :environment/tenant-id] [:scope :environment/run-id]]]
      (is (nil? (check (assoc-in approval (into [:admission] path) (random-uuid))))))
    (doseq [path [[:request :key] [:request :plan-ref] [:request :plan-digest]]]
      (is (nil? (check (assoc-in approval (into [:admission] path) "other")))))
    (doseq [bad [(update-in input [:target :policy-revision] inc)
                 (assoc-in input [:target :verified-isolation] #{})
                 (assoc input :image (str "localhost:5000/sbx/orders@sha256:" (apply str (repeat 64 "d"))))]]
      (is (nil? (dispatch/resolve-orders basis approval bad now))))))

(deftest ^{:stratum 1} preserve-the-original-time-and-the-service-shares
  (let [[basis approval input now] (admission)
        select #(dispatch/resolve-orders basis approval input (.plusSeconds now %))
        result (select 0)
        expires (:expires-at approval)]
    (is (m/validate environment/Request (:environment result)))
    (is (= result (select 899)))
    (is (nil? (select 900)))
    (is (= {:target (:target approval) :policy :allow :expires-at expires
            :environment (merge (:scope basis)
                                {:environment/contract-version environment/contract-version
                                 :environment/template-hash (get-in basis [:request :plan-digest])
                                 :environment/principal-id (:principal approval)
                                 :environment/policy-hash (:policy-hash approval)
                                 :environment/isolation :isolation/shared-kernel
                                 :environment/expires-at expires
                                 :environment/limits {:limits/cpu-millicores 800 :limits/memory-mib 1856
                                                      :limits/ephemeral-storage-mib 3968}})}
           result))
    (let [later (assoc approval :expires-at (.plusSeconds now 3600))
          deadline (.plusSeconds now 1800)]
      (is (= deadline (:expires-at (dispatch/resolve-orders basis later input (.plusSeconds now 1799)))))
      (is (nil? (dispatch/resolve-orders basis later input deadline))))))

(deftest ^{:stratum 1} reject-matching-malformed-inputs
  (let [[basis approval input now] (admission)]
    (doseq [bad [(assoc basis :operation-id "other") (assoc basis :scope (sorted-map "wrong" 1))
                 (assoc-in basis [:request :version] "2.0") (assoc-in basis [:request :key] "bad key")
                 (assoc-in basis [:scope :environment/run-id] nil)
                 (assoc-in basis [:scope :environment/placement-id] (random-uuid))]]
      (is (nil? (dispatch/resolve-orders bad (assoc approval :admission bad) input now))))
    (doseq [key [:target :principal]]
      (is (nil? (dispatch/resolve-orders basis (assoc approval key "foreign") input now))))
    (is (nil? (dispatch/resolve-orders basis approval input nil)))
    (is (nil? (dispatch/resolve-orders basis approval nil now)))
    (is (= Instant/MAX (:expires-at (dispatch/resolve-orders
                                     basis (assoc approval :admitted-at (.minusSeconds Instant/MAX 2)
                                                  :expires-at Instant/MAX)
                                     input (.minusSeconds Instant/MAX 1)))))))
