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
(ns ai.miniforge.sandbox-lifecycle.service-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-lifecycle.cursor-test :refer [context]]
   [ai.miniforge.sandbox-lifecycle.fixtures :as event]
   [ai.miniforge.sandbox-lifecycle.interface.acquisition :as acquisition]
   [ai.miniforge.sandbox-lifecycle.interface.operation :as op]
   [ai.miniforge.sandbox-lifecycle.window-test :as fixture]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is]])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)
   (java.util.concurrent Semaphore)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} with-store [test!]
  (let [root (.toFile (Files/createTempDirectory "sandbox-operation-" (make-array FileAttribute 0)))]
    (try
      (let [directory (str root)
            raw (ledger/file-ledger directory)]
        (test! {:directory directory :expected (store/store-identity! raw true)
                :custody (signing/memory-custody) :gate (Semaphore. Integer/MAX_VALUE)}))
      (finally (doseq [file (reverse (file-seq root))] (Files/delete (.toPath file)))))))

(def ^{:stratum 0} initial
  {:action "create" :requestedAt event/instant :changedAt event/instant :state "admitted"})

(def ^{:stratum 0} expected
  {:tenant (get event/base "tenantId") :operation (get event/base "operationId")
   :producer "controller" :source nil :target nil :generation nil})

(defn- ^{:stratum 0} encode [item] (.getBytes ^String (json/generate-string item) "UTF-8"))

(defn- ^{:stratum 0} provisioning [scope scenario]
  (let [{:keys [tenant operation producer]} scope
        id (parse-uuid operation)
        now (java.time.Instant/parse event/instant)
        attempt (random-uuid)
        event-id (fn [position]
                   (let [ref (if (= scenario position) (random-uuid) attempt)
                         key (str "sandbox/1.0/" tenant "/" operation "/" position "/" ref)]
                     (java.util.UUID/nameUUIDFromBytes (.getBytes key "UTF-8"))))
        denied? (= :deny scenario)
        target (random-uuid)]
    {:now now :attempt attempt :target target
     :facts {:tenant (parse-uuid tenant) :operation id :producer producer :policy "policy-1"
             :event (random-uuid) :request (random-uuid) :digest (apply str (repeat 64 "a"))}
     :decision (assoc (event/sample "sandbox.decided") "position" 2 "eventId" (str (event-id 2))
                      "payload" {"decision" (if denied? "deny" "allow") "decisionRef" operation
                                 "reasonCode" (if denied? "policy" "authorized")})
     :step {:revision 1 :event (event-id 3) :attempt attempt :from "admitted" :to "provisioning" :at now}
     :success {:operation-id id :outcome :acquired :environment-id target :generation 1}
     :failure {:operation-id id :outcome :failed}}))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} withhold-denied-records
  (with-store
    (fn [ports]
      (let [calls (atom 0)
            policy (fn [_] (swap! calls inc) true)
            read! #(op/read! ports context %1 %2)
            data (encode (event/sample "sandbox.requested"))
            record! #(op/append! ports %1 %2 %3 %4)]
        (is (= :forbidden (read! :snapshot (constantly false))))
        (is (= :forbidden (op/read! ports (dissoc context :authorization) :snapshot policy)))
        (doseq [directory ["relative" (str "/" (char 0) "x")]]
          (is (= :unavailable (op/read! (assoc ports :directory directory) context :snapshot policy))))
        (is (zero? @calls))
        (is (= :missing (read! :snapshot policy)))
        (doseq [value [(assoc expected :producer "other") (assoc expected :generation 3)
                       (assoc expected :tenant (str (random-uuid))) (assoc expected :extra true)]]
          (is (anomaly/anomaly? (record! value 8192 data initial))))
        (is (anomaly/anomaly? (record! expected 0 data initial)))
        (is (anomaly/anomaly? (record! expected 8192 data {:state "admitted"})))
        (is (anomaly/anomaly? (record! expected 8192 data (assoc initial :cancellable true))))
        (is (= :missing (read! :snapshot policy)))
        (is (= {:ledger/revision 1} (record! expected 8192 data initial)))
        (is (= :forbidden (read! :snapshot #(not (contains? % :cursor)))))
        (let [snapshot (read! :snapshot policy)
              token (:cursor snapshot)]
          (is (= :forbidden (read! :snapshot #(not (contains? % :cancellable)))))
          (is (= [1 false] ((juxt :operationRevision :cancellable) snapshot)))
          (is (not (contains? (read! {:cursor nil} policy) :cancellable)))
          (is (= initial (select-keys snapshot (keys initial))))
          (is (= [] (:events (read! {:cursor token} policy))))
          (is (= :invalid (op/read! ports (assoc context :caller "other") {:cursor token} policy)))
          (is (= :unavailable (op/read! (assoc ports :custody (signing/memory-custody)) context :snapshot policy)))
          (is (= :unavailable (op/read! (assoc ports :gate (Semaphore. 0)) context :snapshot policy)))
          (is (= {:ledger/revision 2} (op/expire! ports (:stream context) fixture/expiry fixture/release)))
          (is (= {:expired 2} (read! {:cursor nil} policy)))
          (is (= [] (:events (read! {:cursor token} policy))))
          (is (= {:ledger/revision 2} (record! expected 8192 data initial)))
          (is (= snapshot (read! :snapshot policy))))))))

(deftest ^{:stratum 1} refuse-a-replaced-ledger-before-writing
  (with-store
    (fn [ports]
      (with-store
        (fn [other]
          (let [moved (assoc ports :directory (:directory other))
                data (encode (event/sample "sandbox.requested"))
                save! #(op/append! % expected 8192 data initial)
                read! #(op/read! % context :snapshot fixture/allow)
                gate ^Semaphore (:gate ports)]
            (is (= :unavailable (read! moved)))
            (is (= {} (:anomaly/data (save! moved))))
            (is (= :missing (read! other)))
            (is (= :missing (read! ports)))
            (is (= Integer/MAX_VALUE (.availablePermits gate)))
            (is (= {:ledger/revision 1} (save! ports)))
            (is (= :unavailable (read! moved)))
            (is (= :missing (read! other)))
            (is (= "admitted" (:state (read! ports))))
            (is (= Integer/MAX_VALUE (.availablePermits gate)))))))))

(deftest ^{:stratum 1} preserve-the-full-event-timestamp-in-the-operation
  (doseq [[earlier instant] [["2026-01-01T00:00:00.9999999990Z" "2026-01-01T00:00:00.9999999991Z"]
                             ["2016-12-31t23:59:60.9999999990Z" "2016-12-31t23:59:60.9999999991Z"]]]
    (with-store
      (fn [ports]
        (let [value (assoc initial :requestedAt instant :changedAt instant)
              data (encode (assoc (event/sample "sandbox.requested") "occurredAt" instant "recordedAt" instant))
              save! #(op/append! ports expected 8192 data %)
              read! #(op/read! ports context % fixture/allow)]
          (is (anomaly/anomaly? (save! (assoc value :changedAt earlier))))
          (is (= {:ledger/revision 1} (save! value)))
          (let [snapshot (read! :snapshot)]
            (is (and (map? snapshot) (= value (select-keys snapshot (keys value))))))
          (is (= instant (get-in (read! {:cursor nil}) [:events 0 "occurredAt"]))))))))

(deftest ^{:stratum 1} create-retry-preserves-first-observation
  (with-store
    (fn [ports]
      (let [now (java.time.Instant/parse event/instant)
            later (.plusSeconds now 75)
            facts {:tenant (parse-uuid (:tenant expected)) :operation (parse-uuid (:operation expected))
                   :event (random-uuid) :request (random-uuid) :digest (apply str (repeat 64 "a"))
                   :producer (:producer expected) :policy "policy-1"}
            begin! #(op/start-create! ports %1 %2)
            read! #(op/read! ports context % fixture/allow)
            denied (assoc (event/sample "sandbox.decided") "position" 2 "eventId" (str (random-uuid)))
            changed (assoc initial :state "failed" :changedAt (str later))
            conflict (assoc facts :policy "policy-2")]
        (doseq [bad [nil (sorted-map "x" 1) (assoc facts :grant true) (assoc facts :producer "")
                     (assoc facts :digest "invalid") (dissoc facts :request)]]
          (is (anomaly/anomaly? (begin! bad now))))
        (is (anomaly/anomaly? (op/start-create! (assoc ports :gate (Semaphore. 0)) facts now)))
        (is (= :missing (read! :snapshot)))
        (is (= {:ledger/revision 1} (begin! facts now)))
        (is (= {:ledger/revision 1} (begin! facts later)))
        (is (= [(-> (event/sample "sandbox.requested")
                    (assoc "eventId" (str (:event facts)))
                    (assoc-in ["payload" "requestRef"] (str (:request facts))))]
               (:events (read! {:cursor nil}))))
        (is (anomaly/anomaly? (begin! conflict later)))
        (is (= {:ledger/revision 2} (op/append! ports expected 4096 (encode denied) changed)))
        (is (= {:ledger/revision 2} (begin! facts later)))
        (let [snapshot (read! :snapshot)] (is (and (map? snapshot) (= changed (select-keys snapshot (keys changed))))))
        (is (= {:ledger/revision 3} (op/expire! ports (:stream context) fixture/expiry fixture/release)))
        (is (= {:ledger/revision 3} (begin! facts later)))
        (is (anomaly/anomaly? (begin! (assoc facts :event (random-uuid)) later)))
        (is (anomaly/anomaly? (begin! conflict later)))
        (is (= {:expired 3} (read! {:cursor nil})))))))

(deftest ^{:stratum 1} create-progress-is-conditional
  (with-store
    (fn [ports]
      (let [now (java.time.Instant/parse event/instant)
            facts {:tenant (parse-uuid (:tenant expected)) :operation (parse-uuid (:operation expected))
                   :event (random-uuid) :request (random-uuid) :digest (apply str (repeat 64 "a"))
                   :producer (:producer expected) :policy "policy-1"}
            begin {:event (random-uuid) :attempt (random-uuid) :revision 1
                   :from "admitted" :to "provisioning" :at (.plusSeconds now 1)}
            seed (assoc begin :event (random-uuid) :revision 2 :from "provisioning" :to "seeding"
                        :target "orders" :at (.plusSeconds now 2))
            verify (assoc seed :event (random-uuid) :revision 3 :from "seeding" :to "verifying" :at (.plusSeconds now 3))
            advance! #(op/progress-create! ports facts %)
            read! #(op/read! ports context % fixture/allow)]
        (is (anomaly/anomaly? (advance! begin)))
        (is (= :missing (read! :snapshot)))
        (is (= {:ledger/revision 1} (op/start-create! ports facts now)))
        (doseq [bad [nil (sorted-map "a" "b") (assoc begin :to "ready") (assoc begin :target "early")
                     (assoc begin :revision 0) (assoc begin :revision 2) (assoc begin :at (.minusSeconds now 1))
                     (assoc begin :event (:event facts)) (assoc begin :authority true) seed]]
          (is (anomaly/anomaly? (advance! bad))))
        (is (anomaly/anomaly? (op/progress-create! ports (assoc facts :policy "other") begin)))
        (is (anomaly/anomaly? (op/progress-create! (assoc ports :gate (Semaphore. 0)) facts begin)))
        (is (= 1 (:position (read! :snapshot))))
        (is (= {:ledger/revision 2} (advance! begin)))
        (is (= {:ledger/revision 2} (advance! begin)))
        (is (anomaly/anomaly? (advance! (assoc begin :attempt (random-uuid)))))
        (is (anomaly/anomaly? (advance! (dissoc seed :target))))
        (is (= {:ledger/revision 3} (advance! seed)))
        (is (anomaly/anomaly? (advance! begin)))
        (is (anomaly/anomaly? (advance! (assoc verify :target "other"))))
        (is (= {:ledger/revision 4} (advance! verify)))
        (is (= [4 "verifying" 4 "orders"]
               ((juxt :position :state :operationRevision :environmentId) (read! :snapshot))))
        (let [events (:events (read! {:cursor nil}))]
          (is (= [1 2 3 4] (mapv #(get % "position") events)))
          (is (= [nil nil "orders" "orders"] (mapv #(get % "environmentId") events)))
          (is (= {"from" "seeding" "to" "verifying" "revision" 4 "attemptRef" (str (:attempt verify))}
                 (get (last events) "payload"))))
        (let [failure (assoc verify :revision 4 :event (random-uuid) :from "verifying" :to "failed")]
          (is (= {:ledger/revision 5} (advance! failure)))
          (is (anomaly/anomaly? (advance! verify)))
          (is (= "failed" (:state (read! :snapshot)))))))))

(deftest ^{:stratum 1} observation-positions-are-not-operation-revisions
  (with-store
    (fn [ports]
      (let [now (java.time.Instant/parse event/instant)
            facts {:tenant (parse-uuid (:tenant expected)) :operation (parse-uuid (:operation expected))
                   :event (random-uuid) :request (random-uuid) :digest (apply str (repeat 64 "a"))
                   :producer (:producer expected) :policy "policy-1"}
            denied (assoc (event/sample "sandbox.decided") "position" 2 "eventId" (str (random-uuid)))
            step {:revision 1 :event (random-uuid) :attempt (random-uuid)
                  :from "admitted" :to "refused" :at now}
            read! #(op/read! ports context % fixture/allow)]
        (is (= {:ledger/revision 1} (op/start-create! ports facts now)))
        (is (= {:ledger/revision 2} (op/append! ports expected 4096 (encode denied) initial)))
        (is (= [2 1] ((juxt :position :operationRevision) (read! :snapshot))))
        (is (anomaly/anomaly? (op/record-provision-allow! ports facts (:attempt step) now)))
        (is (anomaly/anomaly? (op/begin-provision! ports facts (:attempt step) now)))
        (is (anomaly/anomaly? (op/progress-create! ports facts (assoc step :revision 2))))
        (is (= {:ledger/revision 3} (op/progress-create! ports facts step)))
        (is (= {:ledger/revision 3} (op/progress-create! ports facts step)))
        (let [snapshot (read! :snapshot)]
          (is (= [3 2 "refused"] ((juxt :position :operationRevision :state) snapshot)))
          (is (not (contains? snapshot :environmentId))))
        (is (= 2 (get-in (read! {:cursor nil}) [:events 2 "payload" "revision"])))))))

(deftest ^{:stratum 1} reject-denial-or-a-substituted-event
  (doseq [scenario [:deny 2 3]]
    (with-store
      (fn [ports]
        (let [{:keys [now facts attempt decision step success failure]} (provisioning expected scenario)
              result (if (= :deny scenario) success failure)]
          (is (= {:ledger/revision 1} (op/start-create! ports facts now)))
          (is (= {:ledger/revision 2} (op/append! ports expected 4096 (encode decision) initial)))
          (is (= {:ledger/revision 3} (op/progress-create! ports facts step)))
          (is (anomaly/anomaly? (acquisition/record! ports facts attempt result now)))
          (is (= 3 (:position (op/read! ports context :snapshot fixture/allow)))))))))

(deftest ^{:stratum 1} publish-only-the-confirmed-acquisition
  (doseq [acquired? [false true]]
    (with-store
      (fn [ports]
        (let [{:keys [now facts attempt target decision step success failure]} (provisioning expected :allow)
              later (.plusSeconds now 5)
              result (if acquired? success failure)
              read! #(op/read! ports context % fixture/allow)
              publish! #(acquisition/record! ports facts attempt %1 %2)]
          (is (= {:ledger/revision 1} (op/start-create! ports facts now)))
          (is (anomaly/anomaly? (publish! result now)))
          (is (= {:ledger/revision 2} (op/append! ports expected 4096 (encode decision) initial)))
          (is (= {:ledger/revision 3} (op/progress-create! ports facts step)))
          (doseq [bad [nil {} (sorted-map "foreign" 1) (assoc result :operation-id (random-uuid))
                       (assoc success :generation 2) (dissoc success :environment-id)
                       (assoc failure :environment-id target) (assoc failure :outcome :uncertain)]]
            (is (anomaly/anomaly? (publish! bad now))))
          (is (anomaly/anomaly? (acquisition/record! ports facts (random-uuid) result now)))
          (is (anomaly/anomaly? (acquisition/record! ports (assoc facts :policy "other") attempt result now)))
          (is (anomaly/anomaly? (publish! result (.minusSeconds now 1))))
          (is (= 3 (:position (read! :snapshot))))
          (is (anomaly/anomaly? (acquisition/record! (assoc ports :gate (Semaphore. 0)) facts attempt result now)))
          (is (= {:ledger/revision 4} (publish! result now)))
          (is (= {:ledger/revision 4} (publish! result later)))
          (is (anomaly/anomaly? (publish! result (.minusSeconds now 1))))
          (is (anomaly/anomaly? (publish! (if acquired? failure success) later)))
          (is (anomaly/anomaly? (publish! (assoc success :environment-id (random-uuid)) later)))
          (let [view (read! :snapshot)
                item (get-in (read! {:cursor nil}) [:events 3])]
            (is (= [4 3 (if acquired? "seeding" "failed") (str now)]
                   ((juxt :position :operationRevision :state :changedAt) view)))
            (is (= (when acquired? (str target)) (:environmentId view) (get item "environmentId")))
            (let [hidden #(not= {:action :sandbox/discover :environmentId (str target)} %)
                  snapshot #(op/read! ports context :snapshot %)]
              (is (= (dissoc view :environmentId) (snapshot hidden)))
              (when acquired? (is (= :forbidden (op/read! ports context {:cursor nil} hidden))))
              (is (= :forbidden (snapshot #(and (hidden %) (not (:cursor %)))))))
            (is (= (when acquired? 1) (get item "leaseGeneration")))))))))

(deftest ^{:stratum 1} retry-terminal-step-after-retention
  (with-store
    (fn [ports]
      (let [now (java.time.Instant/parse event/instant)
            facts {:tenant (parse-uuid (:tenant expected)) :operation (parse-uuid (:operation expected))
                   :event (random-uuid) :request (random-uuid) :digest (apply str (repeat 64 "a"))
                   :producer (:producer expected) :policy "policy-1"}
            refusal {:event (random-uuid) :attempt (random-uuid) :revision 1
                     :from "admitted" :to "refused" :at (.plusSeconds now 86400)}
            advance! #(op/progress-create! ports %1 %2)
            read! #(op/read! ports context % fixture/allow)]
        (is (= {:ledger/revision 1} (op/start-create! ports facts now)))
        (is (= {:ledger/revision 2} (advance! facts refusal)))
        (let [snapshot (read! :snapshot)]
          (doseq [[at revision oldest] [[fixture/expiry 3 2] [(.plusSeconds fixture/expiry 86400) 4 3]]]
            (is (= {:ledger/revision revision} (op/expire! ports (:stream context) at fixture/release)))
            (is (= {:expired oldest} (read! {:cursor nil})))
            (is (= {:ledger/revision revision} (advance! facts refusal)))
            (is (anomaly/anomaly? (advance! (assoc facts :request (random-uuid)) refusal)))
            (is (anomaly/anomaly? (advance! (assoc facts :policy "other") refusal)))
            (is (anomaly/anomaly? (advance! facts (assoc refusal :attempt (random-uuid)))))
            (is (anomaly/anomaly? (advance! facts (assoc refusal :event (random-uuid)))))
            (is (= snapshot (read! :snapshot)))))))))

(deftest ^{:stratum 1} recover-provisioning-after-lost-acknowledgement
  (with-store
    (fn [ports]
      (let [now (java.time.Instant/parse event/instant)
            facts {:tenant (parse-uuid (:tenant expected)) :operation (parse-uuid (:operation expected))
                   :event (random-uuid) :request (random-uuid) :digest (apply str (repeat 64 "a"))
                   :producer (:producer expected) :policy "policy-1"}
            attempt (random-uuid)
            later (.plusSeconds now 30)
            begin! #(op/begin-provision! ports facts attempt %)
            read! #(op/read! ports context % fixture/allow)]
        (is (anomaly/anomaly? (begin! now)))
        (is (= {:ledger/revision 1} (op/start-create! ports facts now)))
        (is (anomaly/anomaly? (begin! (.minusSeconds now 1))))
        (is (anomaly/anomaly? (op/begin-provision! (assoc ports :gate (Semaphore. 0)) facts attempt now)))
        (is (= 1 (:position (read! :snapshot))))
        (is (anomaly/anomaly? (begin! now)))
        (is (anomaly/anomaly? (op/record-provision-allow! ports facts attempt (.minusSeconds now 1))))
        (is (anomaly/anomaly? (op/record-provision-allow! ports (assoc facts :producer "other") attempt now)))
        (is (anomaly/anomaly? (op/record-provision-allow! ports facts nil now)))
        (is (= {:ledger/revision 2} (op/record-provision-allow! ports facts attempt now)))
        (is (= {:ledger/revision 2} (op/record-provision-allow! ports facts attempt later)))
        (is (anomaly/anomaly? (op/record-provision-allow! ports facts (random-uuid) now)))
        (is (anomaly/anomaly? (op/record-provision-allow! ports facts attempt (.minusSeconds now 1))))
        (is (anomaly/anomaly? (op/begin-provision! ports facts (random-uuid) now)))
        (is (= [2 1] ((juxt :position :operationRevision) (read! :snapshot))))
        (is (= {"decision" "allow" "decisionRef" (:operation expected) "reasonCode" "authorized"}
               (get-in (read! {:cursor nil}) [:events 1 "payload"])))
        (is (= {:ledger/revision 3} (begin! now)))
        (is (= {:ledger/revision 3} (begin! later)))
        (is (anomaly/anomaly? (op/record-provision-allow! ports facts attempt later)))
        (is (anomaly/anomaly? (begin! (.minusSeconds now 1))))
        (is (anomaly/anomaly? (op/begin-provision! ports facts (random-uuid) later)))
        (is (anomaly/anomaly? (op/begin-provision! ports (assoc facts :policy "other") attempt later)))
        (is (= ["provisioning" 3 (str now)]
               ((juxt :state :position :changedAt) (read! :snapshot))))
        (is (= (str attempt) (get-in (read! {:cursor nil}) [:events 2 "payload" "attemptRef"])))
        (is (= {:ledger/revision 4}
               (op/progress-create! ports facts {:revision 2 :attempt attempt :event (random-uuid)
                                                 :from "provisioning" :to "failed" :at later})))
        (is (anomaly/anomaly? (begin! later)))
        (is (= "failed" (:state (read! :snapshot))))))))
