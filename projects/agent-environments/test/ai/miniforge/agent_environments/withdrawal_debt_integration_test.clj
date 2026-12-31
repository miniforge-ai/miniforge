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
(ns ai.miniforge.agent-environments.withdrawal-debt-integration-test
  (:require
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-admission.interface.containment :as access]
   [clojure.test :refer [deftest is]])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)
   (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} start (Instant/parse "2026-01-01T00:00:00Z"))

(defn- ^{:stratum 0} exercise! [test!]
  (let [dir (Files/createTempDirectory "sandbox-debt-" (make-array FileAttribute 0))
        root (.getCanonicalFile (.toFile dir))
        db (ledger/file-ledger (str root))
        id (store/store-identity! db true)
        custody (signing/memory-custody)
        reopen #(hash-map :ledger (ledger/file-ledger (str root)) :expected id :custody custody)
        address {:tenant (random-uuid) :operation (random-uuid) :event (random-uuid)}]
    (try
      (test! reopen address)
      (finally
        (doseq [file (reverse (file-seq root))] (Files/delete (.toPath file)))))))

(defn- ^{:stratum 0} publish-error! [open address error]
  (access/retry-audit! (open) address (fn [_] (throw (java.util.concurrent.ExecutionException. error)))))

(defn- ^{:stratum 0} withdraw! [at tenant stops]
  (let [target {:installation (random-uuid) :environment (random-uuid) :session (random-uuid)
                :lease {:lease/tenant-id tenant :lease/task-id (random-uuid) :lease/run-id (random-uuid)
                        :lease/generation 2 :lease/environment-uid "cluster/namespace"}}
        prior {:action :withdraw-access :target target :decision (random-uuid)
               :issued at :expires (.plusSeconds at 60)}
        window (access/arm target prior {:clock (constantly at)
                                         :execution! (fn [_] (swap! stops conj :execution) :applied)
                                         :preview! (fn [_] (swap! stops conj :preview) :unknown)})]
    ((:withdraw! window) target :revocation)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} lost-reply! [open {:keys [tenant] :as address}]
  (let [stops (atom [])
        observation (withdraw! start tenant stops)
        original {:address address :at start :withdrawal observation}
        seen (atom [])
        submit! #(access/retry-audit! (open) address %)
        forbidden (fn [_] (is false "unexpected audit call"))
        retry! #(do (swap! seen conj %) {:confirmed %})]
    (is (= :unknown (submit! forbidden)))
    (is (= :pending (access/retain! (open) address start observation)))
    (is (= :pending (access/retain! (open) address start observation)))
    (is (= :unknown (access/retain! (open) address start (assoc observation :trigger :expiry))))
    (is (= :unknown (access/retain! (open) address (.plusSeconds start 1) observation)))
    (is (= :pending (submit! (fn [x] (retry! x) nil))))
    (is (= :pending (submit! (constantly true))))
    (is (= :pending (submit! #(hash-map :confirmed (assoc-in % [:withdrawal :preview] :applied)))))
    (is (= :recorded (submit! retry!)))
    (is (= :recorded (submit! forbidden)))
    (is (= :recorded (access/retain! (open) address start observation)))
    (is (= [original original] @seen))
    (is (= [:execution :preview] @stops))))

(defn- ^{:stratum 1} protect-report! [open {:keys [tenant] :as address}]
  (let [stop (withdraw! start tenant (atom []))
        retain! #(access/retain! (open) address start %)
        forbidden (fn [_] (is false "unexpected audit call"))
        retry! #(access/retry-audit! % address forbidden)]
    (doseq [bad [nil (sorted-map "other" 1) (assoc stop :audit :recorded)
                 (assoc stop :token "private") (assoc stop :execution :unconfirmed)
                 (assoc-in stop [:prior :target :lease :lease/tenant-id] (random-uuid))]]
      (is (= :unknown (retain! bad))))
    (is (empty? (store/entries (:ledger (open)))))
    (is (= :pending (retain! stop)))
    (doseq [k (keys address)]
      (is (= :unknown (access/retry-audit! (open) (assoc address k (random-uuid)) forbidden))))
    (is (= :unknown (retry! (assoc (open) :custody (signing/memory-custody)))))
    (is (= :unknown (retry! (assoc (open) :ledger (ledger/memory-ledger)))))
    (is (= :unknown (retry! (assoc-in (open) [:expected :other] 1))))
    ;; Revision alone cannot turn the stored pending signature into an acknowledgment.
    (let [db (:ledger (open))
          {:ledger/keys [entry key]} (first (store/entries db))]
      (is (= {:ledger/revision 2} (store/write-entry! db key 1 entry)))
      (is (= :unknown (retry! (open)))))))

(defn- ^{:stratum 1} copy-between-stores! [source destination {:keys [tenant] :as address}]
  (let [original (source)
        other (assoc (destination) :custody (:custody original))
        stop (withdraw! start tenant (atom []))
        published (atom 0)
        publish! (fn [report] (swap! published inc) {:confirmed report})
        copy! (fn [prior]
                (let [{:ledger/keys [key entry]} (first (store/entries (:ledger original)))]
                  (store/write-entry! (:ledger other) key prior entry)))]
    (is (not= (:expected original) (:expected other)))
    (is (= :pending (access/retain! original address start stop)))
    (is (= {:ledger/revision 1} (copy! nil)))
    (is (= :unknown (access/retain! other address start stop)))
    (is (= :unknown (access/retry-audit! other address (fn [_] (swap! published inc) nil))))
    (is (zero? @published))
    (is (= :recorded (access/retry-audit! (source) address publish!)))
    (is (= {:ledger/revision 2} (copy! 1)))
    (is (= :unknown (access/retry-audit! other address publish!)))
    (is (= 1 @published))))

(defn- ^{:stratum 1} audit-failures! [open {:keys [tenant] :as address}]
  (let [report (withdraw! start tenant (atom []))
        fail! (partial publish-error! open address)]
    (is (= :pending (access/retain! (open) address start report)))
    (is (= :unknown (fail! (java.io.IOException. "private"))))
    (is (thrown? AssertionError (fail! (AssertionError. "fatal"))))
    (let [result (fail! (InterruptedException.))
          interrupted? (Thread/interrupted)]
      (is interrupted?)
      (is (= :unknown result)))
    (is (= :recorded (access/retry-audit! (open) address #(hash-map :confirmed %))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-recover-a-lost-reply-without-replaying-withdrawal
  (exercise!
   lost-reply!))

(deftest ^{:stratum 2} test-require-the-original-scope-and-protected-record
  (exercise!
   protect-report!))

(deftest ^{:stratum 2} test-preserve-critical-audit-failures
  (exercise!
   audit-failures!))

(deftest ^{:stratum 2} test-reject-report-and-acknowledgment-copied-between-stores
  (exercise! (fn [source address]
               (exercise! (fn [other _] (copy-between-stores! source other address))))))

(comment (test-require-the-original-scope-and-protected-record))
