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
(ns ai.miniforge.sandbox-lifecycle.verification-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-lifecycle.cursor-test :refer [context]]
   [ai.miniforge.sandbox-lifecycle.interface.acquisition :as acquisition]
   [ai.miniforge.sandbox-lifecycle.interface.operation :as op]
   [ai.miniforge.sandbox-lifecycle.interface.verification :as verification]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is]])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)
   (java.time Instant)
   (java.util.concurrent Semaphore)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} with-store [run!]
  (let [root (.toFile (Files/createTempDirectory "verify-orders-" (make-array FileAttribute 0)))]
    (try
      (let [dir (str root)
            db (ledger/file-ledger dir)]
        (run! {:directory dir :expected (store/store-identity! db true)
               :custody (signing/memory-custody) :gate (Semaphore. Integer/MAX_VALUE)}))
      (finally (doseq [file (reverse (file-seq root))] (Files/delete (.toPath file)))))))

(defn- ^{:stratum 0} example [stream status]
  (let [id (parse-uuid (get stream "operationId"))
        env (random-uuid)]
    {:now (Instant/parse "2026-12-27T12:00:00Z")
     :attempt (random-uuid)
     :facts {:tenant (parse-uuid (get stream "tenantId")) :operation id :event (random-uuid)
             :request (random-uuid) :digest (apply str (repeat 64 "a")) :producer "controller" :policy "v1"}
     :receipt {:operation-id id :outcome :acquired :environment-id env :generation 1}
     :proof {:verifier (random-uuid) :evidence (random-uuid) :status status}}))

(defn- ^{:stratum 0} provision! [ports {:keys [facts attempt receipt now]}]
  (is (= {:ledger/revision 1} (op/start-create! ports facts now)))
  (is (= {:ledger/revision 2} (op/record-provision-allow! ports facts attempt now)))
  (is (= {:ledger/revision 3} (op/begin-provision! ports facts attempt now)))
  (is (= {:ledger/revision 4} (acquisition/record! ports facts attempt receipt now))))

(defn- ^{:stratum 0} checkpoint! [ports {:keys [facts attempt receipt now proof]}]
  (let [submit! #(verification/record! ports facts attempt receipt %1 %2 now)]
    (is (anomaly/anomaly? (submit! :finish proof)))
    (is (anomaly/anomaly? (submit! :observe proof)))
    (is (anomaly/anomaly? (submit! :begin proof)))
    (is (= {:ledger/revision 5} (submit! :begin nil)))
    (is (= {:ledger/revision 5} (submit! :begin nil)))
    (is (anomaly/anomaly? (submit! :finish proof)))
    (doseq [bad [nil {} (sorted-map "foreign" 1) (assoc proof :status :ready)
                 (assoc proof :evidence "x") (assoc proof :private true)]]
      (is (anomaly/anomaly? (submit! :observe bad))))
    (is (= {:ledger/revision 6} (submit! :observe proof)))
    (is (= {:ledger/revision 6} (submit! :observe proof)))
    (is (anomaly/anomaly? (submit! :observe (assoc proof :verifier (random-uuid)))))))

(def ^{:private true :stratum 0} small-reply
  "The smallest supported response budget forces the history onto multiple pages."
  1024)

(defn- ^{:stratum 0} encode [data]
  (.getBytes ^String (json/generate-string data) "UTF-8"))

(defn- ^{:stratum 0} single-event [encode-body view event]
  (let [position (get event "position")
        previous (when (> position 1) (str "after" (dec position)))
        token (if (= position (:position view)) (:cursor view) (str "after" position))]
    {:cursor previous :body (encode-body {:events [event] :nextCursor token})}))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} only-the-observed-result-can-complete-this-create
  (doseq [status [:failed :unrun :passed]]
    (with-store
      (fn [ports]
        (let [{:keys [facts attempt receipt now proof] :as trial} (example (:stream context) status)
              read! #(op/read! ports context % (constantly true))
              finish! #(verification/record! %1 facts attempt %2 :finish %3 %4)]
          (provision! ports trial)
          (checkpoint! ports trial)
          (doseq [changed [(assoc proof :evidence (random-uuid)) (assoc proof :verifier (random-uuid))
                           (assoc proof :status (if (= status :passed) :failed :passed))]]
            (is (anomaly/anomaly? (finish! ports receipt changed now))))
          (doseq [bad [(assoc receipt :environment-id (random-uuid)) (assoc receipt :generation 2)
                       (assoc receipt :operation-id (random-uuid))]]
            (is (anomaly/anomaly? (finish! ports bad proof now))))
          (is (anomaly/anomaly? (finish! (assoc ports :gate (Semaphore. 0)) receipt proof now)))
          (is (anomaly/anomaly? (finish! ports receipt proof (.minusSeconds now 1))))
          (is (= [6 4 "verifying"] ((juxt :position :operationRevision :state) (read! :snapshot))))
          (is (= {:ledger/revision 7} (finish! ports receipt proof now)))
          (is (= {:ledger/revision 7} (finish! ports receipt proof (.plusSeconds now 4))))
          (let [events (:events (read! {:cursor nil}))]
            (is (= (name status) (get-in events [5 "payload" "status"])))
            (is (= (str (:evidence proof)) (get-in events [5 "payload" "evidenceRef"])))
            (is (= [7 5 (if (= status :passed) "ready" "failed")]
                   ((juxt :position :operationRevision :state) (read! :snapshot))))))))))

(deftest ^{:stratum 1} reject-a-different-admission-at-verification
  (with-store
    (fn [ports]
      (let [{:keys [facts attempt receipt now] :as trial} (example (:stream context) :passed)
            begin! #(verification/record! ports %1 %2 receipt :begin nil %3)]
        (is (anomaly/anomaly? (begin! facts attempt now)))
        (provision! ports trial)
        (is (anomaly/anomaly? (begin! (assoc facts :request (random-uuid)) attempt now)))
        (is (anomaly/anomaly? (begin! facts (random-uuid) now)))
        (is (anomaly/anomaly? (begin! facts attempt (.minusSeconds now 1))))
        (is (= {:ledger/revision 5} (begin! facts attempt (.plusSeconds now 1))))
        (is (anomaly/anomaly? (begin! facts attempt now)))
        (is (= {:ledger/revision 5} (begin! facts attempt (.plusSeconds now 2))))))))

(deftest ^{:stratum 1} reject-a-seeding-transition-without-a-confirmed-lease
  (with-store
    (fn [ports]
      (let [{:keys [facts attempt receipt now]} (example (:stream context) :passed)
            manual {:event (random-uuid) :attempt attempt :revision 2 :at now
                    :target (str (:environment-id receipt)) :from "provisioning" :to "seeding"}]
        (is (= {:ledger/revision 1} (op/start-create! ports facts now)))
        (is (= {:ledger/revision 2} (op/record-provision-allow! ports facts attempt now)))
        (is (= {:ledger/revision 3} (op/begin-provision! ports facts attempt now)))
        (is (= {:ledger/revision 4} (op/progress-create! ports facts manual)))
        (is (anomaly/anomaly? (verification/record! ports facts attempt receipt :begin nil now)))
        (is (= 4 (:position (op/read! ports context :snapshot (constantly true)))))))))

(defn- ^{:stratum 1} check-pages [{:keys [tenant operation]} view {:keys [events] :as page}]
  (let [check (partial verification/confirmed? tenant operation small-reply (encode view))
        frames (mapv (partial single-event encode view) events)
        replace-body #(assoc-in frames [%1 :body] (encode %2))
        repeat-id (assoc (second events) "eventId" (get (first events) "eventId"))]
    (is (not (check (encode page))))
    (is (check frames))
    (doseq [bad [nil [] (pop frames) (subvec frames 1) (conj frames (peek frames))
                 (assoc frames 1 (first frames)) (assoc-in frames [3 :cursor] "wrong")
                 (update frames 0 dissoc :cursor) (assoc-in frames [0 :cursor] "foreign")
                 (assoc-in frames [0 :extra] true) (assoc-in frames [4 :body] (byte-array (inc small-reply)))
                 (replace-body 1 {:events [] :nextCursor "after2"})
                 (replace-body 1 {:events [repeat-id] :nextCursor "after2"})
                 (replace-body 2 {:events [(first events)] :nextCursor "after3"})
                 (replace-body 6 {:events [(peek events)] :nextCursor "stale"})
                 (-> (replace-body 1 {:events [(second events)] :nextCursor "after1"})
                     (assoc-in [2 :cursor] "after1"))]]
      (is (not (check bad))))))

(deftest ^{:stratum 1} retain-a-late-first-write-for-its-full-recording-year
  (with-store
    (fn [ports]
      (let [{:keys [facts attempt receipt now proof] :as trial} (example (:stream context) :passed)
            admitted (Instant/parse "2026-12-25T12:00:00Z")
            read! #(op/read! ports context % (constantly true))
            encode #(.getBytes ^String (json/generate-string %) "UTF-8")
            expire! #(op/expire! ports (:stream context) (Instant/parse %)
                                 {:terminal? true :hold? false :reconciling? false})]
        (is (anomaly/anomaly? (op/start-create! ports facts now admitted)))
        (is (= :missing (read! :snapshot)))
        (is (= {:ledger/revision 1} (op/start-create! ports facts admitted now)))
        (let [earlier (.minusSeconds admitted 1)
              retry! #(op/start-create! ports %1 %2 earlier)
              before (read! {:cursor nil})]
          (is (= {:ledger/revision 1} (retry! facts admitted)))
          (is (anomaly/anomaly? (retry! facts earlier)))
          (is (anomaly/anomaly? (retry! (assoc facts :request (random-uuid)) admitted)))
          (is (anomaly/anomaly? (retry! facts (str admitted))))
          (is (= before (read! {:cursor nil}))))
        (is (anomaly/anomaly? (op/record-provision-allow! ports facts attempt admitted)))
        (provision! ports trial)
        (checkpoint! ports trial)
        (is (= {:ledger/revision 7} (verification/record! ports facts attempt receipt :finish proof now)))
        (is (= {:ledger/revision 7} (expire! "2027-12-27T11:59:59Z")))
        (let [view (read! :snapshot)
              page (read! {:cursor nil})
              event (first (:events page))]
          (is (= (str admitted) (:requestedAt view) (get event "occurredAt")))
          (is (= (str now) (get event "recordedAt")))
          (is (verification/confirmed? (:tenant facts) (:operation facts) 8192 (encode view) (encode page))))
        (is (= {:ledger/revision 8} (expire! "2027-12-28T00:00:00Z")))
        (is (= {:expired 8} (read! {:cursor nil})))
        (is (= {:ledger/revision 8} (op/start-create! ports facts admitted (.minusSeconds admitted 1))))
        (let [later (Instant/parse "2028-01-01T00:00:00Z")]
          (is (= {:ledger/revision 8} (op/start-create! ports facts admitted later)))
          (is (anomaly/anomaly? (op/start-create! ports facts now later))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} bind-a-ready-snapshot-to-the-entire-operation
  (with-store
    (fn [ports]
      (let [{:keys [facts attempt receipt now proof] :as trial} (example (:stream context) :passed)
            read! #(op/read! ports context % (constantly true))
            matches? #(verification/confirmed? (:tenant facts) (:operation facts) 8192 (encode %1) (encode %2))]
        (provision! ports trial)
        (checkpoint! ports trial)
        (let [pending (read! :snapshot)]
          (is (= {:ledger/revision 7} (verification/record! ports facts attempt receipt :finish proof now)))
          (let [view (read! :snapshot)
                page (read! {:cursor nil})]
            (is (matches? view page))
            (check-pages facts view page)
            (doseq [bad [pending (assoc view :environmentId (str (random-uuid)))
                         (assoc view :position 6) (assoc view :operationRevision 7)
                         (assoc view :cursor "other") (assoc view :action "reset")]]
              (is (not (matches? bad page))))
            (doseq [path [[1 "payload" "decision"] [2 "payload" "attemptRef"] [3 "leaseGeneration"]
                          [4 "environmentId"] [5 "payload" "checkId"] [5 "payload" "status"]
                          [5 "payload" "verifierRef"] [5 "payload" "evidenceRef"] [6 "payload" "to"]]]
              (is (not (matches? view (assoc-in page (into [:events] path) "other")))))
            (doseq [i (range 1 7)]
              (is (not (matches? view (assoc-in page [:events i "eventId"] (str (random-uuid)))))))))))))
