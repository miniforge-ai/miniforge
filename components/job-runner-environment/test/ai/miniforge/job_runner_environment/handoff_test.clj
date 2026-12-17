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
(ns ai.miniforge.job-runner-environment.handoff-test
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-worker.interface :as worker]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.file-durability.interface :as durability]
   [ai.miniforge.job-runner-environment.fixture :as fixture]
   [ai.miniforge.job-runner-environment.interface :as runner]
   [ai.miniforge.worker-model.interface :as model]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} begin [authority plan]
  (let [{:keys [acting request attempt config spend-grant]} plan]
    (:placement/id ((:begin-placement! authority) acting request attempt config (:grant/id spend-grant)))))

(defn- ^{:stratum 0} publication-failure [publish! steps failure-step outage]
  (fn [tmp bytes place!]
    (let [step (swap! steps inc)]
      (cond
        (= failure-step step) (do (publish! tmp bytes place!) outage)
        (= (inc failure-step) step) outage
        :else (publish! tmp bytes place!)))))

(deftest ^{:stratum 0} test-unconfirmed-intent-is-recovered-or-abandoned-before-acquisition
  (doseq [recovery [:retry :abandon]]
    (fixture/with-root
      (fn [root]
        (let [{:keys [options]} (fixture/runtime root)
              authority-options (select-keys options [:environment :generate! :credential-ttl-seconds])
              authority (model/hosted-authority authority-options)
              {:keys [acting request attempt config spend-grant]} (fixture/plan root (random-uuid) {})
              begin! #((:begin-placement! %) acting request attempt config (:grant/id spend-grant))
              published? (atom false)
              publish! durability/publish-bytes!]
          (is (true? ((:placement-ready? authority))))
          (let [failed (with-redefs [durability/publish-bytes! (fn [tmp bytes place!]
                                                               (if @published?
                                                                 (anomaly/anomaly :fault "fixture lost intent acknowledgement" {})
                                                                 (let [result (publish! tmp bytes place!)]
                                                                   (when (str/includes? (String. ^bytes bytes "UTF-8") ":placement/config-digest")
                                                                     (reset! published? true))
                                                                   result)))]
                         (begin! authority))
                peer (model/hosted-authority authority-options)
                id (:placement/id (first ((:pending-placements peer))))]
            (is @published?)
            (is (anomaly/anomaly? failed))
            (is (string? id))
            (case recovery
              :retry (is (= id (:placement/id (begin! peer))))
              :abandon (do (is (= {:placement/no-acquisition? true} ((:close-placement! peer) id)))
                           (is (runner/recover-placement! (:environment options) peer (first ((:pending-placements peer)))))
                           (is (empty? ((:pending-placements peer))))))
            (is (anomaly/anomaly? (begin! peer)))))))))

(deftest ^{:stratum 0} test-only-one-controller-can-begin-a-placement
  (fixture/with-root
    (fn [root]
      (let [{:keys [options]} (fixture/runtime root)
            authority-options (select-keys options [:environment :generate! :credential-ttl-seconds])
            left (model/hosted-authority authority-options)
            right (model/hosted-authority authority-options)
            {:keys [acting request attempt config spend-grant]} (fixture/plan root (random-uuid) {})
            begin! #((:begin-placement! %) acting request attempt config (:grant/id spend-grant))
            entered (promise)
            release (promise)
            publish! durability/publish-bytes!]
        (is (true? ((:placement-ready? left))))
        (is (true? ((:placement-ready? right))))
        (with-redefs [durability/publish-bytes! (fn [tmp bytes place!]
                                                 (when (str/includes? (String. ^bytes bytes "UTF-8") ":placement/config-digest")
                                                   (deliver entered true) @release)
                                                 (publish! tmp bytes place!))]
          (let [winner (future (begin! left))]
            (try
              (is (true? (deref entered 2000 false)))
              (is (anomaly/anomaly? (begin! right)))
              (finally (deliver release true)))
            (is (string? (:placement/id (deref winner 5000 nil))))))
        (is (anomaly/anomaly? (begin! right)))
        (is (= 1 (count ((:pending-placements right)))))))))

(deftest ^{:stratum 0} test-an-old-intent-cannot-resolve-a-replacement-generation
  (fixture/with-root
    (fn [root]
      (let [{:keys [options environment]} (fixture/runtime root)
            authority (model/hosted-authority (select-keys options [:environment :generate! :credential-ttl-seconds]))
            {:keys [acting request attempt config spend-grant provision-grant]} (fixture/plan root (random-uuid) {})
            begin! #((:begin-placement! authority) acting request % config (:grant/id spend-grant))
            first-request (:placement/request (begin! attempt))
            first-lease (:environment/lease (env/acquire! environment acting provision-grant first-request))]
        (is (= first-lease (env/placement-lease environment acting first-request)))
        (is (= :outcome/applied (:call/outcome (env/release! environment acting first-lease))))
        (let [next-request (:placement/request (begin! (inc attempt)))
              next-lease (:environment/lease (env/acquire! environment acting provision-grant next-request))]
          (try
            (is (not= first-lease next-lease))
            (is (= first-lease (env/placement-lease environment acting first-request)))
            (is (= :outcome/applied (:call/outcome (env/release! environment acting first-lease))))
            (is (= next-lease (env/placement-lease environment acting next-request)))
            (finally (env/release! environment acting next-lease))))))))

(deftest ^{:stratum 0} test-credential-digest-is-retained-before-publication
  (fixture/with-root
    (fn [root]
      (let [{:keys [options environment]} (fixture/runtime root)
            authority (model/hosted-authority (select-keys options [:environment :generate! :credential-ttl-seconds]))
            {:keys [acting request attempt config spend-grant provision-grant]} (fixture/plan root (random-uuid) {})
            {:placement/keys [id request]} ((:begin-placement! authority) acting request attempt config (:grant/id spend-grant))
            lease (:environment/lease (env/acquire! environment acting provision-grant request))
            binding (worker/bind acting lease spend-grant config attempt)
            observed (atom nil)
            publish! durability/publish-bytes!]
        (is (= {:ledger/revision 1} ((:record-placement-lease! authority) id lease binding)))
        (is (= {:ledger/revision 1} ((:record-launch! authority) binding fixture/profile)))
        (try
          (with-redefs [durability/publish-bytes! (fn [tmp bytes place!]
                                                   (if (str/includes? (String. ^bytes bytes "UTF-8") ":credential/expires-at")
                                                     (do (reset! observed (:placement/credential-id (first ((:pending-placements authority)))))
                                                         (let [withdrawal (future ((:revoke-credential! authority) @observed))]
                                                           (is (= :anomalies.execution-grant/admission-busy
                                                                  (anomaly/subtype (deref withdrawal 5000 nil)))))
                                                         (anomaly/anomaly :fault "fixture credential publication interrupted" {}))
                                                     (publish! tmp bytes place!)))]
            (let [failed ((:issue-placement-credential! authority) id acting binding fixture/profile)]
              (is (anomaly/anomaly? failed))
              (is (= @observed (get-in failed [:anomaly/data :credential/id])))
              (is (re-matches #"[0-9a-f]{64}" @observed))))
          (is (true? ((:revoke-credential! authority) @observed)))
          (finally (env/release! environment acting lease)))))))

(deftest ^{:stratum 0} test-close-fences-late-credential-reservation
  (fixture/with-root
    (fn [root]
      (let [{:keys [options environment]} (fixture/runtime root)
            authority (model/hosted-authority (select-keys options [:environment :generate! :credential-ttl-seconds]))
            {:keys [acting request attempt config spend-grant provision-grant]} (fixture/plan root (random-uuid) {})
            {:placement/keys [id request]} ((:begin-placement! authority) acting request attempt config (:grant/id spend-grant))
            lease (:environment/lease (env/acquire! environment acting provision-grant request))
            binding (worker/bind acting lease spend-grant config attempt)]
        (try
          (is (= {:ledger/revision 1} ((:record-placement-lease! authority) id lease binding)))
          (is (= {:ledger/revision 1} ((:record-launch! authority) binding fixture/profile)))
          (is (= {} ((:close-placement! authority) id)))
          (is (anomaly/anomaly? ((:issue-placement-credential! authority) id acting binding fixture/profile)))
          (is (= {} ((:close-placement! authority) id)))
          (is (nil? (:placement/credential-id (first ((:pending-placements authority))))))
          (finally (env/release! environment acting lease)))))))

(deftest ^{:stratum 0} test-unconfirmed-issuance-can-be-withdrawn-after-restart
  (fixture/with-root
    (fn [root]
      (let [{:keys [options environment]} (fixture/runtime root)
            authority-options (select-keys options [:environment :generate! :credential-ttl-seconds])
            authority (model/hosted-authority authority-options)
            {:keys [acting request attempt config spend-grant provision-grant]} (fixture/plan root (random-uuid) {})
            {:placement/keys [id request]} ((:begin-placement! authority) acting request attempt config (:grant/id spend-grant))
            lease (:environment/lease (env/acquire! environment acting provision-grant request))
            binding (worker/bind acting lease spend-grant config attempt)
            published? (atom false)
            publish! durability/publish-bytes!]
        (is (= {:ledger/revision 1} ((:record-placement-lease! authority) id lease binding)))
        (is (= {:ledger/revision 1} ((:record-launch! authority) binding fixture/profile)))
        (try
          (let [failed (with-redefs [durability/publish-bytes! (fn [tmp bytes place!]
                                                               (if @published?
                                                                 (anomaly/anomaly :fault "fixture lost issuance acknowledgement" {})
                                                                 (let [result (publish! tmp bytes place!)]
                                                                   (when (str/includes? (String. ^bytes bytes "UTF-8") ":credential/expires-at")
                                                                     (reset! published? true))
                                                                   result)))]
                         ((:issue-placement-credential! authority) id acting binding fixture/profile))
                peer (model/hosted-authority authority-options)
                digest (:placement/credential-id ((:close-placement! peer) id))]
            (is @published?)
            (is (anomaly/anomaly? failed))
            (is (= digest (get-in failed [:anomaly/data :credential/id])))
            (is (:ledger/revision ((:revoke-credential! peer) digest)))
            (is (true? ((:revoke-credential! peer) digest))))
          (finally (env/release! environment acting lease)))))))

(deftest ^{:stratum 0} test-unconfirmed-digest-reservation-can-be-closed-after-restart
  (fixture/with-root
    (fn [root]
      (let [{:keys [options environment]} (fixture/runtime root)
            authority-options (select-keys options [:environment :generate! :credential-ttl-seconds])
            authority (model/hosted-authority authority-options)
            {:keys [acting request attempt config spend-grant provision-grant]} (fixture/plan root (random-uuid) {})
            {:placement/keys [id request]} ((:begin-placement! authority) acting request attempt config (:grant/id spend-grant))
            lease (:environment/lease (env/acquire! environment acting provision-grant request))
            binding (worker/bind acting lease spend-grant config attempt)
            published? (atom false)
            publish! durability/publish-bytes!]
        (is (= {:ledger/revision 1} ((:record-placement-lease! authority) id lease binding)))
        (is (= {:ledger/revision 1} ((:record-launch! authority) binding fixture/profile)))
        (try
          (let [failed (with-redefs [durability/publish-bytes! (fn [tmp bytes place!]
                                                               (if @published?
                                                                 (anomaly/anomaly :fault "fixture lost digest acknowledgement" {})
                                                                 (let [result (publish! tmp bytes place!)]
                                                                   (when (str/includes? (String. ^bytes bytes "UTF-8") ":placement/credential-id")
                                                                     (reset! published? true))
                                                                   result)))]
                         ((:issue-placement-credential! authority) id acting binding fixture/profile))
                peer (model/hosted-authority authority-options)]
            (is @published?)
            (is (anomaly/anomaly? failed))
            (is (= {} ((:close-placement! peer) id)))
            (is (true? ((:revoke-credential! peer) (get-in failed [:anomaly/data :credential/id]))))
            (is (= :outcome/applied (:call/outcome (env/release! environment acting lease))))
            (is (:ledger/revision ((:finish-placement! peer) id)))
            (is (empty? ((:pending-placements peer)))))
          (finally (env/release! environment acting lease)))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-settlement-retries-its-immutable-publication
  (fixture/with-root
    (fn [root]
      (let [{:keys [options]} (fixture/runtime root)
            authority (model/hosted-authority (select-keys options [:environment :generate! :credential-ttl-seconds]))
            plan (fixture/plan root (random-uuid) {})
            id (begin authority plan)
            outage (anomaly/anomaly :fault "fixture settlement lost" {})
            publish! durability/publish-bytes!
            confirm! durability/confirm!
            steps (atom 0)]
        (is (= {} ((:close-placement! authority) id)))
        (with-redefs [durability/publish-bytes! (fn [tmp bytes place!]
                                                   (if (= 3 (swap! steps inc)) outage (publish! tmp bytes place!)))
                      durability/confirm! (fn [file] (if (>= @steps 3) outage (confirm! file)))]
          (is (anomaly/anomaly? ((:finish-placement! authority) id))))
        (let [[pending] ((:pending-placements authority))]
          (is (= id (:placement/id pending)))
          (is (= #{:settled} (:placement/unresolved pending))))
        (is (= {:ledger/revision 1} ((:finish-placement! authority) id)))
        (is (empty? ((:pending-placements authority))))
        (is (= {:ledger/revision 1} ((:finish-placement! authority) id)))))))

(deftest ^{:stratum 1} test-unrelated-policy-publication-does-not-hide-placement
  (fixture/with-root
    (fn [root]
      (let [{:keys [options]} (fixture/runtime root)
            authority (model/hosted-authority (select-keys options [:environment :generate! :credential-ttl-seconds]))
            plan (fixture/plan root (random-uuid) {})
            id (begin authority plan)
            tenant (:acting/tenant-id (:acting plan))
            initial {:policy {:policy/revision "fixture-r1" :policy/destinations {}}}
            next (assoc-in initial [:policy :policy/revision] "fixture-r2")
            outage (anomaly/anomaly :fault "fixture unrelated publication failed" {})
            steps (atom 0)]
        (is (= {:ledger/revision 1} ((:write-controls! authority) tenant nil initial)))
        (with-redefs [durability/publish-bytes! (publication-failure durability/publish-bytes! steps 2 outage)]
          (is (anomaly/anomaly? ((:write-controls! authority) tenant 1 next))))
        (is (= [id] (mapv :placement/id ((:pending-placements authority)))))))))

(deftest ^{:stratum 1} test-unreadable-policy-does-not-hide-a-confirmed-handoff
  (fixture/with-root
    (fn [root]
      (let [{:keys [options]} (fixture/runtime root)
            authority (model/hosted-authority (select-keys options [:environment :generate! :credential-ttl-seconds]))
            plan (fixture/plan root (random-uuid) {})
            id (begin authority plan)
            tenant (:acting/tenant-id (:acting plan))]
        (is (= {:ledger/revision 1}
               ((:write-controls! authority) tenant nil {:policy {:policy/revision "r1" :policy/destinations {}}})))
        (let [directory (io/file root "grants" "model-controls")
              policy-file (some #(when (and (.isFile %) (str/ends-with? (.getName %) ".edn")
                                             (str/includes? (slurp %) (str ":ledger/key " (pr-str (model/hosted-policy-key tenant)))))
                                    %) (file-seq directory))
              peer (model/hosted-authority (select-keys options [:environment :generate! :credential-ttl-seconds]))]
          (is policy-file)
          (spit policy-file "{")
          (is (= [id] (mapv :placement/id ((:pending-placements peer))))))))))
