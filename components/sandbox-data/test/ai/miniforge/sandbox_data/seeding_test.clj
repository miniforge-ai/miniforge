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
(ns ai.miniforge.sandbox-data.seeding-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-data.dataset :as dataset]
   [ai.miniforge.sandbox-data.interface :as data]
   [ai.miniforge.sandbox-data.interface.seed :as seed]
   [ai.miniforge.sandbox-data.readiness-test :as sample]
   [clojure.test :refer [deftest is]])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} ticket []
  {:tenant (random-uuid) :environment (random-uuid) :generation 1 :uid "provider-1"
   :target (random-uuid) :run (random-uuid) :operation (random-uuid) :attempt (random-uuid) :correlation (random-uuid)
   :principal (random-uuid) :session (random-uuid)
   :intent-digest (apply str (repeat 64 "a")) :plan-digest (dataset/fingerprint sample/plan)})

(defn- ^{:stratum 0} with-store [run!]
  (let [root (.toFile (Files/createTempDirectory "seed-" (make-array FileAttribute 0)))
        open #(ledger/file-ledger (str root "/orders"))
        expected (store/store-identity! (open) true)]
    (try
      (run! #(hash-map :ledger (open) :expected expected :authorized? (constantly true)))
      (finally (doseq [file (reverse (file-seq root))] (Files/delete (.toPath file)))))))

(defn- ^{:stratum 0} observed [request challenge]
  (assoc (select-keys request [:tenant :environment]) :challenge challenge :revision 1 :orders sample/joined))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} no-read-or-seed-on-invalid-authority
  (with-store
    (fn [open]
      (let [request (ticket)
            calls (atom 0)
            call! (fn [_] (swap! calls inc))
            submit! #(seed/deliver! %1 %2 sample/plan call!)]
        (doseq [bad [nil {} (sorted-map "bad" 1) (assoc request :generation 2)
                     (assoc request :uid "") (assoc request :proof "private")
                     (assoc request :plan-digest (apply str (repeat 64 "b")))]]
          (is (anomaly/anomaly? (submit! (open) bad))))
        (doseq [ports [(assoc (open) :authorized? (constantly false))
                       (assoc (open) :expected {}) (assoc (open) :ledger (ledger/memory-ledger))]]
          (is (anomaly/anomaly? (submit! ports request))))
        (is (anomaly/anomaly? (seed/reconcile! (open) request sample/plan call!)))
        (is (zero? @calls))
        (is (empty? (store/entries (:ledger (open)))))))))

(deftest ^{:stratum 1} recover-a-lost-application-reply-without-resubmitting
  (with-store
    (fn [open]
      (let [request (ticket)
            baseline (data/orders-baseline sample/plan)
            calls (atom [])
            submit! #(seed/deliver! (open) % sample/plan (fn [body] (swap! calls conj body) nil))
            inspect! #(seed/reconcile! (open) %1 sample/plan %2)
            read! (partial observed request)]
        (is (anomaly/anomaly? (submit! request)))
        (is (= [(assoc (:rows baseline) :fingerprint (:fingerprint baseline))] @calls))
        (is (anomaly/anomaly? (submit! request)))
        (doseq [field [:operation :tenant :principal :session :environment :target :run :attempt :correlation]]
          (let [other (assoc request field (random-uuid))]
            (is (anomaly/anomaly? (submit! other)))
            (is (anomaly/anomaly? (inspect! other (fn [_] (is false)))))))
        (is (= 1 (count @calls)))
        (doseq [bad [(constantly nil) #(assoc (read! %) :revision 2)
                     #(assoc (read! %) :orders []) #(assoc (read! %) :environment (random-uuid))]]
          (is (anomaly/anomaly? (inspect! request bad))))
        (is (= {:ledger/revision 1 :fingerprint (:fingerprint baseline)} (inspect! request read!)))
        (is (= 1 (count @calls)))))))

(deftest ^{:stratum 1} reauthorize-through-the-read
  (with-store
    (fn [open]
      (let [request (ticket)
            active (atom true)
            ports (assoc (open) :authorized? (fn [action claim] (and @active (= claim request) (#{:seed :read} action) true)))
            read! (fn [challenge] (reset! active false) (observed request challenge))]
        (is (= {:revision 1} (seed/deliver! ports request sample/plan (constantly {:revision 1}))))
        (is (anomaly/anomaly? (seed/reconcile! ports request sample/plan read!)))
        (is (false? @active))
        (is (anomaly/anomaly? (seed/reconcile! ports request sample/plan (fn [_] (is false)))))))))

(deftest ^{:stratum 1} withhold-failed-ports-and-keep-interrupts
  (with-store
    (fn [open]
      (let [request (ticket)
            fail! (fn [error]
                    (let [deny! (fn [_ _] (throw (java.util.concurrent.ExecutionException. error)))]
                      (seed/deliver! (assoc (open) :authorized? deny!) request sample/plan (fn [_] (is false)))))]
        (is (anomaly/anomaly? (fail! (ex-info "private" {}))))
        (is (thrown? AssertionError (fail! (AssertionError. "fatal"))))
        (let [result (fail! (InterruptedException.))
              flag (Thread/interrupted)]
          (is flag)
          (is (anomaly/anomaly? result)))
        (is (empty? (store/entries (:ledger (open)))))))))

(deftest ^{:stratum 1} withhold-receipt-if-the-baseline-changed-at-submission
  (with-store
    (fn [open]
      (let [request (ticket)
            db (:ledger (open))
            submit! (fn [{:keys [fingerprint]}]
                      (let [scope (assoc (select-keys request [:tenant :environment]) :fingerprint fingerprint)]
                        (is (= 2 (:ledger/revision (data/pay-order! db scope 4281 1))))
                        {:revision 1}))]
        (is (anomaly/anomaly? (seed/deliver! (open) request sample/plan submit!)))
        (is (anomaly/anomaly? (seed/reconcile! (open) request sample/plan (fn [_] (is false)))))))))

(deftest ^{:stratum 1} bind-both-parts-of-the-provider-identity
  (with-store
    (fn [open]
      (let [cluster (random-uuid)
            namespace-id (random-uuid)
            request (assoc (ticket) :uid (str cluster "/" namespace-id))
            submit! #(seed/deliver! (open) (assoc request :uid %) sample/plan (constantly {:revision 1}))
            inspect! #(seed/reconcile! (open) (assoc request :uid %) sample/plan %2)]
        (doseq [bad ["cluster/" "/namespace" "cluster//namespace" "a/b/c" "other\n"]]
          (is (anomaly/anomaly? (submit! bad))))
        (is (= {:revision 1} (submit! (:uid request))))
        (doseq [other [(str (random-uuid) "/" namespace-id) (str cluster "/" (random-uuid))]]
          (is (anomaly/anomaly? (inspect! other (fn [_] (is false))))))
        (is (= 1 (:ledger/revision (inspect! (:uid request) (partial observed request)))))))))

(deftest ^{:stratum 1} preserve-critical-causes-during-reconciliation
  (with-store
    (fn [open]
      (let [request (ticket)
            fail! (fn [cause]
                    (let [read! (fn [_] (throw (java.io.IOException. "private" cause)))]
                      (seed/reconcile! (open) request sample/plan read!)))]
        (is (= {:revision 1} (seed/deliver! (open) request sample/plan (constantly {:revision 1}))))
        (is (anomaly/anomaly? (fail! (ex-info "missing" {}))))
        (is (thrown-with-msg? AssertionError #"fatal" (fail! (AssertionError. "fatal"))))
        (let [[answer flag] (try
                              [(fail! (InterruptedException.)) (.isInterrupted (Thread/currentThread))]
                              (finally (Thread/interrupted)))]
          (is flag)
          (is (anomaly/anomaly? answer)))))))
