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
(ns ai.miniforge.sandbox-data.clone-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.sandbox-data.interface :as data]
   [ai.miniforge.sandbox-data.interface.clone :as clone]
   [ai.miniforge.sandbox-data.interface.seed :as seed]
   [ai.miniforge.sandbox-data.readiness-test :as sample]
   [ai.miniforge.sandbox-data.reset-test :as fixture]
   [ai.miniforge.sandbox-data.seeding-test :as seeding]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} observed [ticket c]
  {:ticket ticket :storage-id (random-uuid) :credential-digest (apply str (repeat 64 c))})

(defn- ^{:stratum 0} scope [ticket]
  (assoc (select-keys ticket [:tenant :environment]) :fingerprint (:fingerprint sample/scope)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} paid! [check!]
  (let [original (seeding/ticket)
        target (assoc (seeding/ticket) :tenant (:tenant original) :target (:target original) :uid "provider-2"
                      :intent-digest (apply str (repeat 64 "d")))
        request {:source (observed original "a") :destination (observed target "b")
                 :project "other" :revision 2}
        read! (fn [challenge] (assoc (select-keys target [:tenant :environment])
                                     :revision 1 :challenge challenge :orders sample/joined))]
    (fixture/with-test-ledger
      (fn [source]
        (is (= {:revision 1} (seed/deliver! (source) original sample/plan (constantly {:revision 1}))))
        (is (= 2 (:ledger/revision (data/pay-order! (:ledger (source)) (scope original) 4281 1))))
        (fixture/with-test-ledger
          (fn [dest]
            (check! {:operation (random-uuid) :source (source) :destination (dest) :authorized? (constantly true)} request read!)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-copy-the-baseline-without-copying-mutable-state
  (paid!
   (fn [{:keys [source destination] :as ports} request read!]
     (let [calls (atom [])
           send! (fn [body] (swap! calls conj body) nil)
           view #(data/outstanding-orders (:ledger %1) (scope (get-in request [%2 :ticket])))
           inspect! #(clone/reconcile! ports %1 sample/plan %2)]
       (is (anomaly/anomaly? (clone/deliver! ports request sample/plan send!)))
       (is (anomaly/anomaly? (clone/deliver! ports request sample/plan send!)))
       (let [{:keys [rows fingerprint]} (data/orders-baseline sample/plan)]
         (is (= [(assoc rows :fingerprint fingerprint)] @calls)))
       (is (= {:revision 2 :orders []} (view source :source)))
       (is (= {:revision 1 :orders sample/joined} (view destination :destination)))
       (doseq [other [nil (random-uuid) (get-in request [:source :ticket :operation])]]
         (is (anomaly/anomaly? (clone/reconcile! (assoc ports :operation other) request sample/plan (fn [_] (is false))))))
       (is (anomaly/anomaly? (inspect! (assoc request :project "different") read!)))
       (is (anomaly/anomaly? (inspect! request #(assoc (read! %) :orders []))))
       (is (= 1 (:ledger/revision (inspect! request read!))))))))

(deftest ^{:stratum 2} test-refuse-to-adopt-a-preexisting-delivery
  (paid!
   (fn [{:keys [destination] :as ports} request read!]
     (let [target (get-in request [:destination :ticket])]
       (is (= {:revision 1} (seed/deliver! destination target sample/plan (constantly {:revision 1}))))
       (is (anomaly/anomaly? (clone/deliver! ports request sample/plan (fn [_] (is false)))))
       (is (anomaly/anomaly? (clone/reconcile! ports request sample/plan read!)))))))

(deftest ^{:stratum 2} test-refuse-reuse-and-recheck-permissions
  (paid!
   (fn [ports request read!]
     (let [never (fn [_] (is false))
           reuse (fn [path] (assoc-in request (cons :destination path) (get-in request (cons :source path))))
           changed (fn [key] (assoc-in request [:source :ticket key] (random-uuid)))]
       (doseq [path [[:storage-id] [:credential-digest] [:ticket :environment] [:ticket :operation]
                     [:ticket :uid] [:ticket :run] [:ticket :attempt] [:ticket :intent-digest]]]
         (is (anomaly/anomaly? (clone/deliver! ports (reuse path) sample/plan never))))
       (doseq [bad [nil {} (sorted-map "bad" 1) (assoc request :revision 1) (assoc request :snapshot true)
                    (changed :session) (changed :tenant) (changed :operation) (changed :target)]]
         (is (anomaly/anomaly? (clone/deliver! ports bad sample/plan never))))
       (doseq [action [:read-source :create-destination :seed]]
         (let [allow? (fn [op r] (and (= request r) (not= op action)))]
           (is (anomaly/anomaly? (clone/deliver! (assoc ports :authorized? allow?) request sample/plan never)))))
       (let [active (atom true)
             guarded (assoc ports :authorized? (fn [_ _] @active))
             send! (fn [_] (reset! active false) {:revision 1})]
         (is (anomaly/anomaly? (clone/deliver! guarded request sample/plan send!)))
         (is (false? @active))
         (is (anomaly/anomaly? (clone/reconcile! guarded request sample/plan never)))
         (is (= 1 (:ledger/revision (clone/reconcile! ports request sample/plan read!)))))))))

(deftest ^{:stratum 2} test-bind-the-destination-and-source-through-observation
  (paid!
   (fn [ports request read!]
     (let [never (fn [_] (is false))
           inspect! (fn [r] (clone/reconcile! ports r sample/plan never))
           send! (fn [_] {:revision 1})]
       (doseq [bad [(assoc ports :destination (:source ports))
                    (assoc-in ports [:source :expected] {})
                    (assoc-in ports [:destination :expected] {})]]
         (is (anomaly/anomaly? (clone/deliver! bad request sample/plan never))))
       (is (= {:revision 1} (clone/deliver! ports request sample/plan send!)))
       (doseq [side [:source :destination]]
         (is (anomaly/anomaly? (inspect! (assoc-in request [side :storage-id] (random-uuid)))))
         (is (anomaly/anomaly? (inspect! (assoc-in request [side :credential-digest] (apply str (repeat 64 "d")))))))
       (let [active (atom true)
             guarded (assoc ports :authorized? (fn [action _] (or (not= action :read-source) @active)))
             observe! (fn [q] (reset! active false) (read! q))]
         (is (anomaly/anomaly? (clone/reconcile! guarded request sample/plan observe!)))
         (is (false? @active)))
       (is (= 1 (:ledger/revision (clone/reconcile! ports request sample/plan read!))))))))

(deftest ^{:stratum 2} test-a-new-source-revision-cannot-adopt-an-earlier-clone
  (paid!
   (fn [{:keys [source] :as ports} request read!]
     (let [source-scope (scope (get-in request [:source :ticket]))
           move! (fn [challenge]
                   (is (= 3 (:ledger/revision (data/reset-orders! (:ledger source) source-scope sample/plan 2))))
                   (read! challenge))
           never (fn [_] (is false "stale claim must stop before an application call"))]
       (is (= {:revision 1} (clone/deliver! ports request sample/plan (constantly {:revision 1}))))
       (is (anomaly/anomaly? (clone/reconcile! ports request sample/plan move!)))
       (is (= 3 (:revision (data/outstanding-orders (:ledger source) source-scope))))
       (doseq [r [request (assoc request :revision 3)]]
         (is (anomaly/anomaly? (clone/reconcile! ports r sample/plan never))))))))
