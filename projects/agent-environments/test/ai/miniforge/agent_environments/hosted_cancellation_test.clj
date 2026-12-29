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
(ns ai.miniforge.agent-environments.hosted-cancellation-test
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-worker.interface :as worker]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.file-durability.interface :as durability]
   [ai.miniforge.job-runner-environment.interface.cancellation :as cancellation]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.worker-model.interface :as model]
   [ai.miniforge.worker-model.interface.placement-evidence :as placement-evidence]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]
           [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} profile
  {:model/profile :native-codex-responses :model/destination :openai/responses
   :model/id "fixture-model" :model/policy-revision "fixture-v1" :model/max-input-chars 10000})

(defrecord ^{:stratum 0} ReceiptWriteFault [delegate]
  store/LedgerStore
  (read-entry [_ key] (store/read-entry delegate key))
  (write-entry! [_ key revision entry]
    (if (:cancel/proof entry)
      (anomaly/anomaly :unavailable "fixture receipt write lost" {})
      (store/write-entry! delegate key revision entry)))
  (entries [_] (store/entries delegate))
  store/DurableLedger
  (durable? [_] (store/durable? delegate))
  store/PinnedStore
  (store-identity! [_ create?] (store/store-identity! delegate create?))
  (probe-pinned! [_] (store/probe-pinned! delegate))
  store/ConfirmEntry
  (confirm-entry! [_ key row] (store/confirm-entry! delegate key row)))

(defn ^{:stratum 0} no-reapply! [& _]
  (throw (AssertionError. "Proof read must not dispatch a new cancellation")))

(defn- ^{:stratum 0} fail-publication-and-undo [receipt-path publish!]
  (let [placed? (atom false)
        refusal (anomaly/anomaly :unavailable "fixture receipt sync lost" {})]
    (fn [tmp bytes place!]
      (cond
        (not (str/starts-with? (str tmp) (str receipt-path "/"))) (publish! tmp bytes place!)
        @placed? refusal
        :else (do (publish! tmp bytes place!) (reset! placed? true) refusal)))))

(defn- ^{:stratum 0} fail-phase-ack [marker interrupted? publish!]
  (let [refusal (anomaly/anomaly :unavailable "fixture settlement acknowledgement lost" {})]
    (fn [tmp bytes place!]
      (if @interrupted?
        refusal
        (let [written (publish! tmp bytes place!)]
          (when (str/includes? (String. ^bytes bytes "UTF-8") marker)
            (reset! interrupted? true))
          written)))))

(defn- ^{:stratum 0} fail-record-confirmation [receipt-path confirm!]
  (fn [file]
    (if (and (str/starts-with? (str file) (str receipt-path "/")) (str/ends-with? (str file) ".edn"))
      (anomaly/anomaly :unavailable "fixture record confirmation lost" {})
      (confirm! file))))

(defn ^{:stratum 0} issue! [root acting kind scope now]
  (let [issued (grant/issue {:principal (str (:acting/principal-id acting)) :effect-class kind
                             :scope scope :constraints {:constraint/max-count 1}
                             :expires-at (.plusSeconds ^Instant now 240)} now)]
    (grant/register! root issued)
    issued))

(defn ^{:stratum 0} with-root [f]
  (let [root (.toFile (Files/createTempDirectory "hosted-cancellation" (make-array FileAttribute 0)))]
    (try (f (.getCanonicalPath root))
         (finally (doseq [file (reverse (file-seq root))] (io/delete-file file true))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} placed! [root environment authority & [{:keys [scope run-id]}]]
  (let [tenant (or (some-> scope first parse-uuid) (random-uuid))
        principal (or (some-> scope second parse-uuid) (random-uuid))
        run-id (or run-id (random-uuid)) task (random-uuid)
        now (Instant/now) digest (hash/content-hash :fixture)
        acting {:acting/tenant-id tenant :acting/principal-id principal :acting/established-at (str now)}
        request {:environment/contract-version env/contract-version :environment/tenant-id tenant
                 :environment/principal-id principal :environment/run-id run-id :environment/task-id task
                 :environment/template-hash digest :environment/policy-hash digest
                 :environment/isolation :isolation/dedicated-kernel :environment/expires-at (.plusSeconds now 120)
                 :environment/limits {:limits/cpu-millicores 500 :limits/memory-mib 512 :limits/ephemeral-storage-mib 1024}}
        provision (issue! root acting :effect/provision (select-keys request [:environment/tenant-id :environment/run-id :environment/task-id]) now)
        spend (issue! root acting :effect/spend {:worker/tenant-id tenant :worker/run-id run-id :worker/task-id task} now)
        config {:config/worker :worker/codex :config/workdir "/work" :config/model (:model/id profile)}
        {:placement/keys [id request]} ((:begin-supervised-placement! authority) acting request 1 config (:grant/id spend)
                                                                                 {:prompt "fixture" :profile profile :gateway-url "https://fixture.invalid/v1"})
        lease (:environment/lease (env/acquire! environment acting provision request))
        binding (worker/bind acting lease spend config 1)
        intent {:intent/tenant-id tenant :intent/principal-id principal :intent/policy-revision "r1"
                :intent/request {:kind :cancel :api-version "1.0" :control-id (random-uuid) :expected {:job-revision 1} :payload {}}}]
    (is (:ledger/revision ((:record-placement-lease! authority) id lease binding)))
    (is (:ledger/revision ((:record-launch! authority) binding profile "https://fixture.invalid/v1")))
    {:handoff (first ((:pending-placements authority)))
     :binding {:control/scope (mapv str [tenant principal]) :control/run-id run-id :control/attempt 1
               :control/intent intent :control/intent-hash (hash/content-hash intent) :control/observed-job-revision 2}}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-hosted-cancel-with-durable-lease-credentials-and-receipt
  (with-root
    (fn [root]
      (let [pin (select-keys (grant/open-admission-store! root) [:store/id :store/backend :store/lock-domain])
            environment (env/create-controller {:provider (env/fake-provider) :clock #(Instant/now)
                                                :emit! (constantly nil) :persist! (constantly nil)
                                                :ledger (env/file-ledger (str root "/leases"))
                                                :model-grant-directory root :model-authority-pin pin})
            authority-options {:environment environment :generate! (constantly nil) :credential-ttl-seconds 60}
            authority (model/hosted-authority authority-options)
            _ (is (true? ((:placement-ready? authority))))
            {:keys [binding handoff]} (placed! root environment authority)
            {:placement/keys [id acting lease] worker-binding :placement/binding} handoff
            initial ((:issue-turn-credential! authority) id acting worker-binding profile)
            renewal ((:issue-turn-credential! authority) id acting worker-binding profile)
            receipt-path (str root "/cancellation-receipts")
            receipt-pin (store/store-identity! (ledger/file-ledger receipt-path) true)
            callbacks (fn [hosted receipt-store current-placement!]
                        (cancellation/ports {:environment environment :authority hosted :receipt-store receipt-store
                                             :receipt-store-pin receipt-pin :with-current-placement! current-placement!}))
            ports (callbacks authority (->ReceiptWriteFault (ledger/file-ledger receipt-path))
                             (fn [_ apply!] (apply! handoff)))
            pending (placement-evidence/read-attachment environment id)
            initial-proof ((:read-control-proof! ports) binding)
            closing-interrupted? (atom false)
            closing-failed (with-redefs [durability/publish-bytes! (fail-phase-ack ":placement/closing? true" closing-interrupted? durability/publish-bytes!)]
                             ((:apply-provider-control! ports) binding))
            retry-authority (model/hosted-authority authority-options)
            closing-before (first ((:pending-placements retry-authority)))
            retry-ports (callbacks retry-authority (->ReceiptWriteFault (ledger/file-ledger receipt-path))
                                   no-reapply!)
            closing-proof (with-redefs [env/cancel! no-reapply!
                                        env/release! (constantly {:call/outcome :outcome/uncertain})]
                            ((:read-control-proof! retry-ports) binding))
            closing-after (placement-evidence/read-attachment environment id)
            interrupted? (atom false)
            failed (with-redefs [env/cancel! no-reapply!
                                 durability/publish-bytes! (fail-phase-ack ":placement/state :settled" interrupted? durability/publish-bytes!)]
                     ((:read-control-proof! retry-ports) binding))]
        (is (= :pending (:placement/state pending)))
        (is (= lease (:placement/lease pending)))
        (is (nil? initial-proof))
        (is (anomaly/anomaly? (placement-evidence/read-attachment environment (hash/content-hash :unattached))))
        (is (string? (:credential/token initial)))
        (is (string? (:credential/token renewal)))
        (is @closing-interrupted?)
        (is (anomaly/anomaly? closing-failed))
        (is (contains? (:placement/unresolved closing-before) :closing))
        (is (anomaly/anomaly? closing-proof))
        (is (= {:placement/state :pending :placement/closing? true} (select-keys closing-after [:placement/state :placement/closing?])))
        (is (anomaly/anomaly? failed))
        (is @interrupted?)
        (is (true? (env/placement-deleted? environment acting lease)))
        (is (contains? (:placement/unresolved (first ((:pending-placements (model/hosted-authority authority-options))))) :settled))
        (is (anomaly/anomaly? ((:read-control-proof! retry-ports) binding)))
        (is (= :settled (:placement/state (placement-evidence/read-attachment environment id))))
        (let [peer (model/hosted-authority authority-options)
              peer-ports (callbacks peer (ledger/file-ledger receipt-path)
                                    no-reapply!)
              failed-publication (with-redefs [durability/publish-bytes! (fail-publication-and-undo receipt-path durability/publish-bytes!)]
                                   ((:read-control-proof! peer-ports) binding))
              reopened (ledger/file-ledger receipt-path)
              unconfirmed (get-in (first (store/entries reopened)) [:ledger/entry :cancel/proof])
              final-ports (callbacks peer reopened no-reapply!)
              failed-confirmation (with-redefs [durability/confirm! (fail-record-confirmation receipt-path durability/confirm!)]
                                    ((:read-control-proof! final-ports) binding))
              proof ((:read-control-proof! final-ports) binding)]
          (is (get-in failed-publication [:anomaly/data :ledger/undo]))
          (is (uuid? (:proof/receipt-id unconfirmed)))
          (is (= :confirm (get-in failed-confirmation [:anomaly/data :ledger/operation])))
          (is (= unconfirmed proof))
          (is (uuid? (:proof/receipt-id proof)))
          (is (true? (env/placement-deleted? environment acting lease)))
          (is (empty? ((:pending-placements peer))))
          (is (anomaly/anomaly? ((:renew-placement-credential! peer) id acting worker-binding profile (:credential/id initial))))
          (is (anomaly/anomaly? ((:renew-placement-credential! peer) id acting worker-binding profile (:credential/id renewal))))
          (is (= proof ((:read-control-proof! final-ports) binding)))
          (is (= proof ((:read-control-proof! final-ports) (dissoc binding :control/observed-job-revision)))))))))
