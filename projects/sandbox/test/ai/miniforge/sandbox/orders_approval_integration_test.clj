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
(ns ai.miniforge.sandbox.orders-approval-integration-test
  (:require
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-admission.interface :as admission]
   [ai.miniforge.sandbox-http.orders-approval :as approval]
   [ai.miniforge.sandbox.service-fixtures :as fx]
   [ai.miniforge.sandbox.worker-fixtures :as w]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} exercise! [{:keys [ports fence target tenant] :as config} id _]
  (let [db (w/storage (:directory ports) "approvals")
        custody (signing/memory-custody)
        basis (admission/provision-input! ports fx/context id)
        end (.plusSeconds w/epoch 60)
        expected {:admission basis :principal fx/actor :target target :policy :allow
                  :admitted-at (.minusSeconds w/epoch 5) :expires-at end
                  :policy-revision 1 :policy-hash fx/digest}
        live (atom true)
        cfg (assoc config :context fx/context :policy-revision 1 :policy-hash fx/digest
                   :expires-at end :approval-store (assoc db :custody custody)
                   :authorized? #(and @live (= expected %)))
        verify #(approval/confirm! % basis false)
        key [:sandbox/orders-approval-v1 tenant id]]
    (is (nil? (approval/confirm! cfg basis true)))
    (.lock fence)
    (try
      (is (nil? (verify cfg)))
      (reset! live false)
      (is (nil? (approval/confirm! cfg basis true)))
      (is (= store/absent (store/read-entry (:ledger db) key)))
      (reset! live true)
      (is (= expected (approval/confirm! cfg basis true)))
      (is (= expected (verify cfg)))
      (is (true? (approval/recheck! cfg expected)))
      (let [raise #(approval/recheck! (assoc cfg :authorized? (fn [_] (throw (RuntimeException. ^Throwable %)))) expected)]
        (is (thrown? AssertionError (raise (AssertionError.))))
        (is (= [nil true] (try [(raise (InterruptedException.)) (.isInterrupted (Thread/currentThread))]
                               (finally (Thread/interrupted))))))
      (let [again (assoc cfg :authorized? (constantly true))
            other (w/storage (:directory ports) "substitute")
            row (store/read-entry (:ledger db) key)]
        (is (= 1 (:ledger/revision row)))
        (is (= {:ledger/revision 1} (store/write-entry! (:ledger other) key nil (:ledger/entry row))))
        (is (nil? (verify (assoc cfg :approval-store (assoc other :custody custody)))))
        (is (nil? (verify (sorted-map "bad" true))))
        (is (nil? (verify (assoc cfg :authorized? (fn [_] (throw (java.io.IOException.)))))))
        (is (thrown? AssertionError (verify (assoc cfg :authorized? (fn [_] (throw (AssertionError.)))))))
        (is (nil? (approval/confirm! cfg (assoc basis :operation-id (random-uuid)) true)))
        (doseq [[path value] [[[:context :session] (random-uuid)]
                              [[:context :snapshot :revision] 2]
                              [[:context :snapshot :controllers fx/actor] (random-uuid)]
                              [[:context :snapshot :actions] #{:sandbox/read}]
                              [[:ports :clock] (constantly end)]
                              [[:ports :clock] (constantly (.minusSeconds w/epoch 6))]
                              [[:approval-store :custody] (signing/memory-custody)]
                              [[:approval-store :expected] (:expected other)]
                              [[:policy-hash] (apply str (repeat 64 "c"))]
                              [[:expires-at] (.plusSeconds end 1)]
                              [[:tenant] (random-uuid)] [[:target] (random-uuid)]
                              [[:policy-revision] 2] [[:authorized?] (constantly :indeterminate)]]]
          (is (nil? (approval/confirm! (assoc-in again path value) basis true))))
        (doseq [[field value] [[:transport-hash fx/digest] [:cluster nil] [:policy-hash (apply str (repeat 64 "c"))] [:target (random-uuid)]
                               [:expires-at (.plusSeconds end 1)] [:policy-revision 2]]]
          (is (not (approval/recheck! (assoc cfg field value) expected))))
        (is (= row (store/read-entry (:ledger db) key)))
        (is (= expected (verify (assoc-in cfg [:approval-store :ledger]
                                          (:ledger (w/storage (:directory ports) "approvals"))))))
        (is (nil? (verify (assoc cfg :authorized? (let [calls (atom 0)] (fn [_] (= 1 (swap! calls inc))))))))
        (reset! live false)
        (is (nil? (verify cfg)))
        (reset! live true)
        (is (= expected (verify cfg))))
      (finally (.unlock fence)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} preserve-approval-on-reopen
  (w/scenario! (.minusSeconds w/epoch 5) exercise!))

(comment (preserve-approval-on-reopen))
