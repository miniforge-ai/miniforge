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
(ns ai.miniforge.relation-checker.decision-test
  (:require
   [ai.miniforge.relation-checker.fixtures :as fixture]
   [ai.miniforge.relation-checker.interface :as checker]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} person (random-uuid))

(def ^{:stratum 0} other (random-uuid))

(def ^{:stratum 0} agent-id (random-uuid))

(def ^{:stratum 0} human-id (random-uuid))

(def ^{:stratum 0} second-id (random-uuid))

(def ^{:stratum 0} foreign (random-uuid))

(defn ^{:stratum 0} actor [id kind]
  {:principal/id id :principal/tenant-id fixture/tenant
   :principal/kind kind :principal/display-name "developer"})

(defn ^{:stratum 0} resource [creator]
  {:kind :sandbox/environment :id (random-uuid) :tenant fixture/tenant
   :project fixture/project :creator [:tenant creator]})

(def ^{:stratum 0} check-access (checker/activate fixture/policy))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} alice (actor human-id :human))

(def ^{:stratum 1} bob (actor second-id :human))

(def ^{:stratum 1} worker (actor agent-id :agent-instance))

(def ^{:stratum 1} own (resource person))

(def ^{:stratum 1} peer (resource other))

(def ^{:stratum 1} snapshot
  {:tenant fixture/tenant :revision 1 :mapping-revision 1
   :controllers {human-id person second-id other}
   :assignments {[:tenant person] #{[fixture/issuer "dev"]}}})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} scope-and-principals
  (doseq [who [bob worker (actor human-id :service) (assoc alice :principal/tenant-id foreign)]]
    (is (= :deny (check-access snapshot who :sandbox/read own))))
  (doseq [obj [peer (assoc own :project foreign) (assoc own :tenant foreign) (dissoc own :creator)]]
    (is (= :deny (check-access snapshot alice :sandbox/exec obj))))
  (is (= :deny (check-access snapshot alice :run/read own)))
  (is (= :deny (check-access snapshot alice :sandbox/preview own)))
  (is (= :allow (check-access snapshot alice :sandbox/read peer)))
  (is (= :allow (check-access snapshot alice :sandbox/exec own)))
  (let [direct (assoc-in snapshot [:assignments [:agent-instance agent-id]] #{[fixture/issuer "dev"]})]
    (is (= :allow (check-access direct worker :sandbox/read own)))
    (is (= :deny (check-access direct worker :sandbox/exec own)))))

(deftest ^{:stratum 2} refuse-missing-or-invalid-authority
  (doseq [bad [nil {} (assoc snapshot :mapping-revision 2)
               (assoc-in snapshot [:assignments [:tenant person]] #{["wrong-issuer" "dev"]})
               (assoc-in snapshot [:assignments [:tenant person]]
                         #{[fixture/issuer "dev"] [fixture/issuer "b"] [fixture/issuer "c"]})]]
    (is (= :indeterminate (check-access bad alice :sandbox/read own))))
  (is (= :indeterminate (check-access snapshot alice :sandbox/read (assoc own :workflow {})))))

(deftest ^{:stratum 2} explicit-denial-on-one-object
  (let [pin [:roles/block 1]
        blocked (-> fixture/policy
                    (assoc-in [:sets pin] {:kind :sandbox/environment :includes #{}
                                           :allow #{} :own #{} :deny #{:sandbox/read}})
                    (assoc-in [:bindings [fixture/tenant fixture/issuer "blocked"]]
                              [{:set pin :project fixture/project :object (:id own)}]))
        decide (checker/activate blocked)
        current (update-in snapshot [:assignments [:tenant person]] conj [fixture/issuer "blocked"])]
    (is (= :deny (decide current alice :sandbox/read own)))
    (is (= :allow (decide current alice :sandbox/read peer)))))

(deftest ^{:stratum 2} authorized-projection
  (let [objects [(assoc own :tenant foreign) peer (assoc own :project foreign) own]
        page (checker/visible check-access snapshot alice objects)
        revoked (assoc snapshot :revision 2 :assignments {})]
    (testing "Select before counting, paging or streaming"
      (is (= [peer own] page))
      (is (= 2 (count page)))
      (is (= [peer] (take 1 page)))
      (is (= page (filter #(= :allow (check-access snapshot alice :sandbox/read %)) objects))))
    (is (empty? (checker/visible check-access revoked alice objects)))
    (is (empty? (checker/visible check-access nil alice objects)))))

(deftest ^{:stratum 2} page-only-visible-objects
  (let [objects [(assoc own :tenant foreign) peer (assoc own :project foreign) own]
        first-page (checker/page check-access snapshot alice objects 1 nil)
        cursor (:next first-page)
        next-page (checker/page check-access snapshot alice objects 1 cursor)]
    (is (= 2 (:total first-page)))
    (is (= [peer] (:objects first-page)))
    (is (= [own] (:objects next-page)))
    (is (nil? (:next next-page)))
    (is (nil? (checker/page check-access snapshot bob objects 1 cursor)))
    (is (nil? (checker/page check-access (update snapshot :revision inc) alice objects 1 cursor)))
    (let [current (update snapshot :mapping-revision inc)
          refreshed (checker/activate (update fixture/policy :revision inc))]
      (is (= [peer] (:objects (checker/page refreshed current alice objects 1 nil))))
      (is (nil? (checker/page refreshed current alice objects 1 cursor))))
    (is (= {:objects [] :total 0} (checker/page check-access snapshot bob objects 1 nil)))))

(deftest ^{:stratum 2} hidden-cursor-and-watch
  (let [cursor (:next (checker/page check-access snapshot alice [peer own] 1 nil))
        unknown (assoc cursor :after [:sandbox/environment foreign])]
    (is (nil? (checker/page check-access snapshot alice [peer own] 1 unknown)))
    (is (nil? (checker/page check-access snapshot alice [own] 1 cursor)))
    (is (nil? (checker/page check-access snapshot alice [own] 0 nil)))
    (is (= [own] (checker/visible check-access snapshot alice [own])))
    (is (= [] (checker/visible check-access (assoc snapshot :controllers {}) alice [own])))))

(deftest ^{:stratum 2} same-group-in-another-tenant
  (let [local (assoc snapshot :tenant foreign)
        tenant-user (assoc alice :principal/tenant-id foreign)
        object (assoc own :tenant foreign)]
    (is (= :indeterminate (check-access local tenant-user :sandbox/read object)))
    (is (= :deny (check-access local tenant-user :sandbox/read own)))
    (is (= :deny (check-access snapshot alice :sandbox/read object)))))

(deftest ^{:stratum 2} resource-kind-and-project-scope
  (doseq [[kind action] [[:sandbox/project :sandbox/create]
                         [:sandbox/definition :sandbox/plan]
                         [:sandbox/dataset :sandbox/use]
                         [:sandbox/operation :sandbox/cancel]]]
    (let [policy (-> fixture/policy
                     (assoc :sets {fixture/developer {:kind kind :includes #{} :allow #{action} :own #{} :deny #{}}}))
          decide (checker/activate policy)
          object {:tenant fixture/tenant :id fixture/project :project fixture/project :kind kind}]
      (is (= :allow (decide snapshot alice action object)))
      (is (= :deny (decide snapshot alice action own)))
      (is (= :deny (decide snapshot alice action (assoc object :project foreign))))
      (is (= :deny (decide snapshot worker action object)))
      (when (= kind :sandbox/project)
        (is (= :deny (decide snapshot alice action (assoc object :id foreign))))))))

(deftest ^{:stratum 2} project-discovery-before-paging
  (let [project {:kind :sandbox/project :tenant fixture/tenant :id fixture/project :project fixture/project}
        objects [(assoc project :tenant foreign) project own]
        policy (assoc fixture/policy :sets
                      {fixture/developer {:kind :sandbox/project :allow #{:sandbox/discover}
                                          :includes #{} :own #{} :deny #{}}})
        discover (checker/activate policy)
        create (checker/activate (assoc-in policy [:sets fixture/developer :allow] #{:sandbox/create}))]
    (is (= :deny (discover snapshot alice :sandbox/read project)))
    (is (= [] (checker/visible create snapshot alice objects)))
    (is (= [] (checker/visible discover snapshot bob objects)))
    (is (= :allow (discover snapshot alice :sandbox/discover project)))
    (is (= [project] (checker/visible discover snapshot alice objects)))
    (is (= {:total 1 :objects [project]} (checker/page discover snapshot alice objects 1 nil)))))

(deftest ^{:stratum 2} one-group-across-resource-kinds
  (let [project {:kind :sandbox/project :tenant fixture/tenant :id fixture/project :project fixture/project}
        pin [:roles/creator 1]
        policy (-> fixture/policy
                   (assoc-in [:sets pin] {:kind :sandbox/project :includes #{} :allow #{:sandbox/create}
                                          :own #{} :deny #{}})
                   (assoc-in [:bindings [fixture/tenant fixture/issuer "dev"]]
                             [{:project fixture/project :set pin}
                              {:project fixture/project :set fixture/developer}]))
        decide (checker/activate policy)]
    (is (fn? decide))
    (when (fn? decide)
      (is (= :deny (decide snapshot alice :sandbox/create (assoc project :id foreign :project foreign))))
      (is (= :deny (decide snapshot alice :sandbox/exec peer)))
      (is (= :deny (decide snapshot worker :sandbox/exec own)))
      (is (= :allow (decide snapshot alice :sandbox/create project)))
      (is (= :allow (decide snapshot alice :sandbox/exec own))))))

(deftest ^{:stratum 2} denial-within-one-group
  (let [pin [:roles/block 1]
        blocked {:project fixture/project :set pin :object (:id own)}
        allowed {:project fixture/project :set fixture/developer}
        policy (assoc-in fixture/policy [:sets pin] {:kind :sandbox/environment :includes #{}
                                                     :allow #{} :own #{} :deny #{:sandbox/read}})]
    (doseq [rules [[allowed blocked] [blocked allowed]]]
      (let [decide (checker/activate (assoc-in policy [:bindings [fixture/tenant fixture/issuer "dev"]] rules))]
        (is (fn? decide))
        (when (fn? decide)
          (is (= :deny (decide snapshot alice :sandbox/read own)))
          (is (= :allow (decide snapshot alice :sandbox/read peer))))))))
