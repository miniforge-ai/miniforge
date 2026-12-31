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
(ns ai.miniforge.sandbox-http.removal-test
  (:require
   [ai.miniforge.sandbox-http.removal :as removal]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} invalid! [check query report]
  (doseq [bad [nil {} (sorted-map "a" 0)
               (assoc report :execution :unknown) (assoc report :preview :active) (dissoc report :preview)
               (assoc report :observation (:challenge query)) (dissoc report :observation)
               (assoc report :workload (random-uuid)) (assoc report :node "other")
               (assoc report :cluster (random-uuid)) (assoc report :namespace (random-uuid))
               (assoc-in report [:query :challenge] (random-uuid))
               (assoc-in report [:query :target :lease :lease/generation] 2)
               (assoc-in report [:query :target :owner] (random-uuid))
               (assoc report :inventory {}) (assoc-in report [:inventory :kubernetes] 0.0)
               (assoc-in report [:inventory :volumes] -1) (assoc-in report [:inventory :containers] :unknown)
               (assoc-in report [:inventory :retained] 1) (assoc report :partial true)]]
    (is (nil? (check bad)))))

(defn- ^{:stratum 0} refuse! [object installation query]
  (doseq [invalid [(dissoc object :operation) (dissoc object :installation) (dissoc object :owner)
                   (update object :lease dissoc :lease/run-id) (assoc-in object [:lease :extra] true)
                   (assoc-in object [:lease :lease/environment-uid] "not-an-allocation")
                   (assoc-in object [:lease :lease/environment-uid] (str (random-uuid) "/1-1-1-1-1"))
                   (assoc-in object [:lease :lease/generation] 2)]]
    (let [home (assoc installation :object invalid)
          request (assoc query :target invalid)]
      (is (nil? (removal/observe! home (fn [_] (is false "incomplete target")) request))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-observe-complete-cleanup
  (let [cluster (random-uuid) name-id (random-uuid) env (random-uuid)
        lease {:lease/task-id env :lease/tenant-id (random-uuid) :lease/run-id (random-uuid)
               :lease/generation 1 :lease/environment-uid (str cluster "/" name-id)}
        object {:operation (random-uuid) :installation (random-uuid) :environment env :lease lease :owner (random-uuid)}
        query {:target object :challenge (random-uuid)}
        workload (random-uuid)
        installation {:object object :workload workload :node "sbx-local"}
        report {:query query :workload workload :node "sbx-local" :cluster cluster :namespace name-id
                :namespace-state :absent :observation (random-uuid) :execution :withdrawn :preview :withdrawn
                :inventory {:kubernetes 0 :sandboxes 0 :containers 0 :volumes 0}}
        check (fn [v] (removal/observe! installation (constantly v) query))]
    (invalid! check query report)
    (doseq [key [:kubernetes :sandboxes :containers :volumes]]
      (is (nil? (check (update report :inventory dissoc key))))
      (is (nil? (check (assoc-in report [:inventory key] 1)))))
    (let [still (assoc-in report [:inventory :kubernetes] 1)
          present (assoc still :namespace-state :present)]
      (is (nil? (check (assoc still :namespace-state :unknown))))
      (is (nil? (check (assoc report :namespace-state :present))))
      (is (= (assoc query :observation (:observation report) :status :withdrawn) (check present))))
    (doseq [bad [(assoc-in query [:target :installation] (random-uuid))
                 (assoc-in query [:target :lease :lease/generation] 2)
                 (dissoc query :challenge)]]
      (is (nil? (removal/observe! installation (fn [_] (is false)) bad))))
    (doseq [node [".invalid" "node..internal" "node-" "node." (apply str (repeat 64 "z"))]]
      (is (nil? (removal/observe! (assoc installation :node node) (fn [_] (is false "malformed node")) query))))
    (refuse! object installation query)
    (is (= (assoc query :observation (:observation report) :status :absent) (check report)))))

(comment (test-observe-complete-cleanup))
