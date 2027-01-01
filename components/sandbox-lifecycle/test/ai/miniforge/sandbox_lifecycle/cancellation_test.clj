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
(ns ai.miniforge.sandbox-lifecycle.cancellation-test
  (:require
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-lifecycle.cancellation-log :as log]
   [ai.miniforge.sandbox-lifecycle.cursor-test :refer [context]]
   [ai.miniforge.sandbox-lifecycle.fixtures :as event]
   [ai.miniforge.sandbox-lifecycle.interface.acquisition :as acquisition]
   [ai.miniforge.sandbox-lifecycle.interface.cancellation :as cancel]
   [ai.miniforge.sandbox-lifecycle.interface.verification :as verification]
   [ai.miniforge.sandbox-lifecycle.interface.operation :as op]
   [ai.miniforge.sandbox-lifecycle.recording :as recording]
   [ai.miniforge.sandbox-lifecycle.service-test :as fx]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is]])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)
           (java.time Instant)
           (java.util.concurrent Semaphore)
           (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} target (parse-uuid (:operation fx/expected)))

(defn- ^{:stratum 0} exercise! [check!]
  (let [path (Files/createTempDirectory "cancellation-" (make-array FileAttribute 0))
        db (ledger/file-ledger (str path))
        fence (ReentrantLock.)
        journal {:directory (str path) :expected (store/store-identity! db true)
                 :custody (signing/memory-custody) :gate (Semaphore. 1)}
        decision {:decision (random-uuid) :project (random-uuid) :policy-revision 1}
        ports {:tenant (parse-uuid (:tenant fx/expected)) :journal journal :fence fence :capacity 2}
        actor {:tenant (:tenant ports) :session (random-uuid) :principal (random-uuid) :caller "operator"
               :clock #(Instant/parse event/instant)
               :read! (fn [_ _] :allow) :control! (fn [_ _] decision)}]
    (.lock fence)
    (try
      (check! ports actor db)
      (finally
        (.unlock fence)
        (doseq [file (reverse (file-seq (.toFile path)))] (Files/delete (.toPath file)))))))

(defn- ^{:stratum 0} record! [{:keys [journal]} action state]
  (let [data (-> (event/sample "sandbox.requested")
                 (assoc-in ["payload" "action"] action)
                 (assoc-in ["payload" "requestRef"] (str (random-uuid))))
        projection (assoc fx/initial :action action :state state)]
    (is (= {:ledger/revision 1}
           (op/append! journal fx/expected 8192 (.getBytes (json/generate-string data) "UTF-8") projection)))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} request
  {:key "stop-1" :path (str "/v1/operations/" target "/cancel")
   :body {"version" "1.0" "arguments" {"operationRevision" 1}}})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} durable-request-before-allocation
  (exercise!
   (fn [ports actor _]
     (let [invoke! #(cancel/request! ports % request)
           retry! #(cancel/request! (assoc-in ports [:journal :gate] (Semaphore. 1)) actor %)
           next-request (assoc-in request [:body "arguments" "operationRevision"] 2)]
       (is (= :unavailable (cancel/state! ports target)))
       (is (true? (cancel/initialize! ports)))
       (is (= :not-found (invoke! actor)))
       (record! ports "create" "admitted")
       (is (= :clear (cancel/state! ports target)))
       (is (= :conflict (retry! next-request)))
       (is (= :forbidden (invoke! (assoc actor :control! (constantly :deny)))))
       (is (= :not-found (invoke! (assoc actor :read! (constantly :deny)))))
       (is (= :unavailable (invoke! (assoc actor :control! (constantly :allow)))))
       (is (= :clear (cancel/state! ports target)))
       (let [id (invoke! actor)]
         (is (uuid? id))
         (is (not= target id))
         (let [nested (assoc request :path (str "/v1/operations/" id "/cancel") :key "nested")
               hidden (assoc actor :read! (constantly :deny))]
           (is (= :not-found (cancel/request! ports hidden nested)))
           (is (= :conflict (cancel/request! ports actor nested))))
         (is (= :requested (cancel/state! ports target)))
         (is (= id (retry! request)))
         (is (= id (invoke! (assoc actor :control! (constantly :deny)))))
         (is (= :not-found (invoke! (assoc actor :read! (constantly :deny)))))
         (is (= :conflict (retry! next-request)))
         (is (= :conflict (retry! (assoc request :key "another"))))
         (is (= :conflict (invoke! (assoc actor :session (random-uuid)))))
         (is (not (true? (cancel/initialize! ports))))
         (is (= :requested (cancel/state! ports target)))
         (is (= :unavailable (cancel/state! (assoc-in ports [:journal :custody] (signing/memory-custody)) target))))))))

(deftest ^{:stratum 2} refuse-terminal-and-control-operations
  (doseq [[action state] [["create" "failed"] ["clone" "ready"] ["cancel" "admitted"]
                          ["destroy" "admitted"] ["revoke-preview" "admitted"] ["cleanup" "admitted"]]]
    (exercise!
     (fn [ports actor _]
       (is (true? (cancel/initialize! ports)))
       (record! ports action state)
       (is (= :conflict (cancel/request! ports actor request)))
       (is (= :clear (cancel/state! ports target)))))))

(deftest ^{:stratum 2} authenticated-tenant-and-fresh-scope
  (exercise!
   (fn [{:keys [fence journal] :as ports} actor _]
     (let [invoke! #(cancel/request! ports % request)
           release! (fn [& args]
                      (.unlock fence)
                      (apply (:control! actor) args))
           later (assoc (event/sample "sandbox.decided") "position" 2 "eventId" (str (random-uuid))
                        "recordedAt" "2026-01-01T00:00:01Z")]
       (is (true? (cancel/initialize! ports)))
       (record! ports "create" "admitted")
       (doseq [bad [(assoc-in request [:body "version"] "2.0")
                    (assoc-in request [:body "leaseGeneration"] 1)
                    (assoc-in request [:body "arguments" "operationRevision"] -1)
                    (assoc request :path "/v1/operations/unknown/cancel")]]
         (is (= :invalid (cancel/request! ports actor bad))))
       (doseq [field [:tenant :session :caller :principal]]
         (is (= :invalid (invoke! (dissoc actor field)))))
       (is (= :invalid (invoke! (assoc actor :tenant (random-uuid)))))
       (is (= :unavailable (cancel/request! (assoc-in ports [:journal :gate] (Semaphore. 0)) actor request)))
       (try
         (is (= :unavailable (invoke! (assoc actor :control! release!))))
         (finally (when-not (.isHeldByCurrentThread fence) (.lock fence))))
       (is (= :clear (cancel/state! ports target)))
       (is (= {:ledger/revision 2}
              (op/append! journal fx/expected 8192 (.getBytes (json/generate-string later) "UTF-8") fx/initial)))
       (is (= :unavailable (invoke! actor)))
       (is (= :clear (cancel/state! ports target)))
       (is (uuid? (invoke! (assoc actor :clock #(Instant/parse (get later "recordedAt"))))))
       (is (= :unavailable (cancel/settle-unstarted! ports target)))))))

(deftest ^{:stratum 2} restart-after-lost-reply
  (exercise!
   (fn [{:keys [tenant] :as ports} actor db]
     (let [address [:sandbox/cancellations-v1 tenant]
           restart (assoc-in ports [:journal :gate] (Semaphore. 1))
           publish! log/publish!
           lose! (fn [state requests]
                   (is (true? (publish! state requests)))
                   nil)]
       (is (true? (cancel/initialize! ports)))
       (record! ports "clone" "provisioning")
       (with-redefs [log/publish! lose!]
         (is (= :unavailable (cancel/request! ports actor request))))
       (let [row (store/read-entry db address)
             id (get-in row [:ledger/entry :requests 0 :operation])]
         (is (uuid? id))
         (is (= :requested (cancel/state! restart target)))
         (is (= id (cancel/request! restart (assoc actor :control! (constantly :deny)) request)))
         (is (= :not-found (cancel/request! restart (assoc actor :read! (constantly :deny)) request)))
         (is (= row (store/read-entry db address)))
         (let [path (str (get-in ports [:journal :directory]) "/other")
               other (ledger/file-ledger path)
               copy (update ports :journal assoc :directory path :expected (store/store-identity! other true))]
           (is (= :unavailable (cancel/state! copy target)))
           (is (= {:ledger/revision 1} (store/write-entry! other address nil {})))
           (is (= {:ledger/revision 2} (store/write-entry! other address 1 (:ledger/entry row))))
           (is (= :unavailable (cancel/state! copy target))))
         (is (= {:ledger/revision 3} (store/replace-entry! db address row
                                                           (update (:ledger/entry row) :requests conj {}))))
         (is (= :unavailable (cancel/state! restart target)))
         (is (= :unavailable (cancel/request! restart actor request))))))))

(deftest ^{:stratum 2} cancellation-has-its-own-replay
  (exercise!
   (fn [{:keys [journal] :as ports} actor _]
     (is (true? (cancel/initialize! ports)))
     (record! ports "create" "admitted")
     (let [id (cancel/request! ports actor request)
           scope (assoc-in context [:stream "operationId"] (str id))
           read! #(op/read! journal scope % (constantly true))
           snapshot (read! :snapshot)
           events (:events (read! {:cursor nil}))]
       (is (uuid? id))
       (is (= id (cancel/readable! ports actor id)))
       (is (= id (cancel/readable! ports (dissoc actor :control! :clock) id)))
       (is (= :unavailable (cancel/readable! ports (dissoc actor :read!) id)))
       (is (= :not-found (cancel/readable! ports actor (random-uuid))))
       (is (= :not-found (cancel/readable! ports (assoc actor :read! (constantly :deny)) id)))
       (is (= :unavailable (cancel/readable! ports (assoc actor :tenant (random-uuid)) id)))
       (is (= ["cancel" "admitted" 1 2 false] ((juxt :action :state :operationRevision :position :cancellable) snapshot)))
       (is (= ["sandbox.requested" "sandbox.decided"] (mapv #(get % "type") events)))
       (is (= ["cancel" "allow"] [(get-in events [0 "payload" "action"]) (get-in events [1 "payload" "decision"])]))
       (is (= (str id) (get-in events [0 "operationId"])))
       (is (not-any? #(= (str target) %) (tree-seq coll? seq events)))
       (is (= id (cancel/request! ports actor request)))
       (is (= events (:events (read! {:cursor nil}))))
       (is (= "admitted" (:state (op/read! journal context :snapshot (constantly true)))))))))

(deftest ^{:stratum 2} resume-partial-publication
  (doseq [position [1 2]]
    (exercise!
     (fn [{:keys [journal tenant] :as ports} actor db]
       (is (true? (cancel/initialize! ports)))
       (record! ports "create" "admitted")
       (let [save! recording/save!
             drop-reply! (fn [db custody scope row event view]
                           (let [result (save! db custody scope row event view)]
                             (when-not (= position (get event "position")) result)))
             restart (assoc-in ports [:journal :gate] (Semaphore. 1))]
         (with-redefs [recording/save! drop-reply!]
           (is (= :unavailable (cancel/request! ports actor request))))
         (is (= :requested (cancel/state! restart target)))
         (let [register (store/read-entry db [:sandbox/cancellations-v1 tenant])
               id (get-in register [:ledger/entry :requests 0 :operation])
               scope (assoc-in context [:stream "operationId"] (str id))
               events! #(:events (op/read! journal scope {:cursor nil} (constantly true)))
               before (events!)
               hidden (assoc actor :read! (constantly :deny))
               retry (assoc actor :control! (fn [& _] (is false "repeated control")))]
           (is (= position (count before)))
           (is (= (if (= position 2) id :unavailable) (cancel/readable! restart actor id)))
           (is (= before (events!)))
           (is (= :not-found (cancel/request! restart hidden request)))
           (is (= before (events!)))
           (is (= id (cancel/request! restart retry request)))
           (is (= [1 2] (mapv #(get % "position") (events!))))
           (is (= before (subvec (events!) 0 position)))
           (is (= register (store/read-entry db [:sandbox/cancellations-v1 tenant])))))))))

(deftest ^{:stratum 2} require-confirmed-admission
  (exercise!
   (fn [{:keys [tenant] :as ports} actor db]
     (is (true? (cancel/initialize! ports)))
     (record! ports "create" "admitted")
     (let [save! recording/save!
           missing! (fn [db custody scope row event view]
                      (if (= 2 (get event "position"))
                        {:ledger/revision 2}
                        (save! db custody scope row event view)))]
       (with-redefs [recording/save! missing!]
         (is (= :unavailable (cancel/request! ports actor request))))
       (let [register (store/read-entry db [:sandbox/cancellations-v1 tenant])
             id (get-in register [:ledger/entry :requests 0 :operation])]
         (is (= :requested (cancel/state! ports target)))
         (is (= :unavailable (cancel/readable! ports actor id)))
         (is (= id (cancel/request! ports actor request)))
         (is (= id (cancel/readable! ports actor id))))))))

(deftest ^{:stratum 2} stop-before-claim
  (doseq [lost [2 3]]
    (exercise!
     (fn [{:keys [journal] :as ports} actor _]
       (is (true? (cancel/initialize! ports)))
       (record! ports "create" "admitted")
       (is (= :unavailable (cancel/settle-unstarted! ports target)))
       (let [id (cancel/request! ports actor request)
             scope (assoc-in context [:stream "operationId"] (str id))
             snapshot #(op/read! journal % :snapshot (constantly true))
             restart (assoc-in ports [:journal :gate] (Semaphore. 1))
             save! recording/save!
             save-lost! (fn [db custody key row event view]
                          (let [written (save! db custody key row event view)]
                            (when-not (= lost (get event "position")) written)))]
         (is (uuid? id))
         (is (= :unavailable (cancel/settle-unstarted! ports (random-uuid))))
         (with-redefs [recording/save! save-lost!]
           (is (= :unavailable (cancel/settle-unstarted! ports target))))
         (is (= "cancelled" (:state (snapshot context))))
         (is (= (if (= lost 2) "admitted" "succeeded") (:state (snapshot scope))))
         (is (= :cancelled (cancel/settle-unstarted! restart target)))
         (is (= :cancelled (cancel/settle-unstarted! restart target)))
         (is (= id (cancel/request! restart actor request)))
         (is (= :requested (cancel/state! restart target)))
         (is (= ["cancelled" 2 2] ((juxt :state :position :operationRevision) (snapshot context))))
         (is (= ["succeeded" 3 2] ((juxt :state :position :operationRevision) (snapshot scope)))))))))

(deftest ^{:stratum 2} resume-removal-after-a-lost-journal-reply
  (doseq [lost [7 8 3]]
    (exercise!
     (fn [{:keys [journal] :as ports} actor _]
       (let [at (Instant/parse event/instant)
             env (random-uuid)
             attempt (random-uuid)
             facts {:tenant (:tenant ports) :operation target :event (random-uuid) :request attempt
                    :producer "controller" :policy "v1" :digest (apply str (repeat 64 "a"))}
             receipt {:operation-id target :outcome :acquired :environment-id env :generation 1}
             proof {:verifier (random-uuid) :evidence (random-uuid) :status :passed}
             save! recording/save!
             save-lost! (fn [db custody key row item view]
                          (let [written (save! db custody key row item view)]
                            (when-not (= lost (get item "position")) written)))
             stop! #(cancel/request! ports (assoc actor :clock (constantly (.plusSeconds at 1)))
                                     (assoc-in request [:body "arguments" "operationRevision"] 4))
             verify! #(verification/record! journal facts attempt receipt :observe proof
                                            (if (= 8 lost) at (.plusSeconds at 2)))
             settle! #(cancel/settle-removed! % facts env (random-uuid) (.plusSeconds at 3))]
         (is (true? (cancel/initialize! ports)))
         (is (= {:ledger/revision 1} (op/start-create! journal facts at)))
         (is (= {:ledger/revision 2} (op/record-provision-allow! journal facts attempt at)))
         (is (= {:ledger/revision 3} (op/begin-provision! journal facts attempt at)))
         (is (= {:ledger/revision 4} (acquisition/record! journal facts attempt receipt at)))
         (is (= {:ledger/revision 5} (verification/record! journal facts attempt receipt :begin nil at)))
         (when (= 8 lost) (is (= {:ledger/revision 6} (verify!))))
         (let [id (stop!)
               _ (when (not= 8 lost) (is (= {:ledger/revision 6} (verify!))))
               control (assoc-in context [:stream "operationId"] (str id))
               snapshot #(op/read! journal % :snapshot (constantly true))
               restart (assoc-in ports [:journal :gate] (Semaphore. 1))]
           (is (uuid? id))
           (is (nil? (cancel/settle-removed! ports facts (random-uuid) (random-uuid) at)))
           (is (nil? (cancel/settle-removed! ports (assoc facts :event (random-uuid)) env (random-uuid) at)))
           (is (nil? (cancel/settle-removed! ports facts env (random-uuid) (.minusSeconds at 1))))
           (when (not= 8 lost)
             (is (nil? (cancel/settle-removed! ports facts env (random-uuid) (.plusSeconds at 1)))))
           (with-redefs [recording/save! save-lost!] (is (nil? (settle! ports))))
           (is (= (if (= 3 lost) "succeeded" "admitted") (:state (snapshot control))))
           (is (= :cancelled (settle! restart)))
           (is (= :cancelled (settle! restart)))
           (is (= ["cancelled" 8 5] ((juxt :state :position :operationRevision) (snapshot context))))
           (is (= ["succeeded" 3 2] ((juxt :state :position :operationRevision) (snapshot control))))))))))

(deftest ^{:stratum 2} refuse-later-work
  (doseq [[action state] [["create" "provisioning"] ["create" "seeding"] ["reset" "admitted"] ["clone" "admitted"]]]
    (exercise!
     (fn [{:keys [journal] :as ports} actor _]
       (is (true? (cancel/initialize! ports)))
       (record! ports action state)
       (is (uuid? (cancel/request! ports actor request)))
       (is (= :unavailable (cancel/settle-unstarted! ports target)))
       (is (= state (:state (op/read! journal context :snapshot (constantly true)))))))))

(deftest ^{:stratum 2} require-an-unbound-create-request
  (doseq [extra [{"sourceEnvironmentId" "original"} {}]]
    (exercise!
     (fn [{:keys [journal] :as ports} actor _]
       (let [request-event (event/sample "sandbox.requested")
             data (if (empty? extra) request-event
                      (assoc-in (merge request-event extra) ["payload" "requestRef"] (str (random-uuid))))
             scope (assoc fx/expected :source (get extra "sourceEnvironmentId"))
             bytes (.getBytes (json/generate-string data) "UTF-8")]
         (is (true? (cancel/initialize! ports)))
         (is (= {:ledger/revision 1} (op/append! journal scope 8192 bytes fx/initial)))
         (is (uuid? (cancel/request! ports actor request)))
         (is (= :unavailable (cancel/settle-unstarted! ports target)))
         (is (= "admitted" (:state (op/read! journal context :snapshot (constantly true))))))))))

(comment (durable-request-before-allocation))
