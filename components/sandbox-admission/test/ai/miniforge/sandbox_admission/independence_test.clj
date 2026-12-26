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
(ns ai.miniforge.sandbox-admission.independence-test
  (:require
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-admission.fixtures :as fx]
   [ai.miniforge.sandbox-admission.independence :as conflict]
   [ai.miniforge.sandbox-admission.interface :as admission]
   [ai.miniforge.sandbox-admission.interface.approval :as review]
   [clojure.test :refer [deftest is]])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} worker
  {:tenant (random-uuid) :principal (random-uuid) :controller (random-uuid)
   :session (random-uuid) :kind :agent-instance})

(def ^{:stratum 0} basis
  {:operation (random-uuid) :task (random-uuid) :attempt 1
   :revision 3 :mapping-revision 2 :transaction (apply str (repeat 64 "c"))})

(def ^{:stratum 0} epoch (Instant/parse "2026-01-01T00:00:00Z"))

(defn ^{:stratum 0} snapshot-for [producer approver]
  {:tenant (:tenant producer) :revision 3 :mapping-revision 2
   :controllers {(:principal producer) (:controller producer) (:principal approver) (:controller approver)}})

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} reviewer
  (assoc worker :principal (random-uuid) :session (random-uuid) :kind :human :controller (random-uuid)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} require-independent-control-at-commit
  (let [snapshot (snapshot-for worker reviewer)
        ack {:basis basis :worker worker :reviewer reviewer :decision :approve
             :issued epoch :expires (.plusSeconds epoch 60)}
        check #(review/independent? snapshot basis worker reviewer % epoch)]
    (doseq [who [worker (assoc worker :session (random-uuid))
                 (assoc reviewer :principal (:principal worker))
                 (assoc worker :kind :human :session (random-uuid))
                 (assoc reviewer :controller (:controller worker))
                 (assoc reviewer :session (:session worker))
                 (assoc reviewer :tenant (random-uuid))
                 (assoc reviewer :kind :service)
                 (dissoc reviewer :controller) (assoc reviewer :name "approved")]]
      (is (not (review/independent? (assoc-in snapshot [:controllers (:principal who)] (:controller who))
                                    basis worker who (assoc ack :reviewer who) epoch))))
    (doseq [bad [(assoc ack :decision :deny)
                 (assoc ack :issued (.plusSeconds epoch 1))
                 (assoc ack :expires epoch)
                 (assoc-in ack [:worker :session] (random-uuid))
                 (assoc-in ack [:reviewer :controller] (random-uuid))
                 (assoc-in ack [:basis :transaction] (apply str (repeat 64 "b")))
                 (assoc-in ack [:basis :operation] (random-uuid))
                 (assoc-in ack [:basis :task] (random-uuid))
                 (update-in ack [:basis :attempt] inc)
                 (update-in ack [:basis :revision] inc)
                 (update-in ack [:basis :mapping-revision] inc)
                 (sorted-map "wrong" true)]]
      (is (not (check bad))))
    (is (check ack))))

(deftest ^{:stratum 2} recheck-the-controlling-person-and-both-revisions
  (let [snapshot (snapshot-for worker reviewer)
        ack {:basis basis :worker worker :reviewer reviewer :decision :approve
             :issued epoch :expires (.plusSeconds epoch 60)}
        check #(review/independent? % basis worker reviewer ack epoch)]
    (doseq [stale [nil (sorted-map "key" true)
                   (assoc snapshot :tenant (random-uuid))
                   (update snapshot :revision inc)
                   (update snapshot :mapping-revision inc)
                   (update snapshot :controllers dissoc (:principal worker))
                   (update snapshot :controllers dissoc (:principal reviewer))
                   (assoc snapshot :controllers (sorted-map "key" 1))
                   (assoc-in snapshot [:controllers (:principal worker)] (:controller reviewer))
                   (assoc-in snapshot [:controllers (:principal reviewer)] (:controller worker))]]
      (is (not (check stale))))
    (is (check snapshot))))

(deftest ^{:stratum 2} recovering-the-request-does-not-transfer-approval
  (fx/with-store
    (fn [open]
      (let [result (admission/record-create! (open) fx/context fx/request)
            entry (:ledger/entry (first (store/entries (:ledger (open)))))
            producer (assoc (dissoc (:actor entry) :caller) :kind :human :controller (:person entry))
            next-login (assoc producer :session (random-uuid))
            other (assoc reviewer :tenant (:tenant producer))
            snapshot (assoc-in (:snapshot fx/context) [:controllers (:principal other)] (:controller other))
            current {:operation (:operation-id entry) :task (:task-id entry) :attempt (:attempt entry)
                     :transaction (:checksum entry) :revision (:revision entry) :mapping-revision (:mapping-revision entry)}
            check (fn [person]
                    (review/independent? snapshot current producer person
                                         {:basis current :worker producer :reviewer person :decision :approve
                                          :issued epoch :expires (.plusSeconds epoch 60)} epoch))]
        (is (uuid? (:operation-id result)))
        (is (= result (admission/record-create! (open) (assoc fx/context :session (:session next-login)) fx/request)))
        (is (false? (check next-login)))
        (is (true? (check other)))))))

(deftest ^{:stratum 2} use-exact-controller-entries-from-a-sorted-snapshot
  (let [snapshot (snapshot-for worker reviewer)
        ack {:basis basis :worker worker :reviewer reviewer :decision :approve
             :issued epoch :expires (.plusSeconds epoch 60)}
        check #(review/independent? (assoc snapshot :controllers %) basis worker reviewer ack epoch)
        ordered (into (sorted-map) (:controllers snapshot))
        ;; Simulate an ordering which aliases an unlisted reviewer to a listed principal.
        other (random-uuid)
        rank #(if (= % (:principal worker)) 0 1)
        aliased (sorted-map-by #(compare (rank %1) (rank %2))
                               (:principal worker) (:controller worker) other (:controller reviewer))]
    (is (true? (check ordered)))
    (is (= (:controller reviewer) (get aliased (:principal reviewer))))
    (is (false? (check aliased)))
    (is (false? (check (assoc ordered other "unknown"))))
    (is (false? (check (sorted-map "key" (random-uuid)))))))

(deftest ^{:stratum 2} malformed-input-never-reaches-conflict-checks
  (let [snapshot (snapshot-for worker reviewer)
        ack {:basis basis :worker worker :reviewer reviewer :decision :approve
             :issued epoch :expires (.plusSeconds epoch 60)}
        args [snapshot basis worker reviewer ack epoch]
        calls (atom 0)]
    (with-redefs [conflict/independent? (fn [& _] (swap! calls inc) true)]
      (doseq [i (range (count args))]
        (is (false? (apply review/independent? (assoc args i nil)))))
      (is (zero? @calls))
      (is (true? (apply review/independent? args)))
      (is (= 1 @calls)))))
