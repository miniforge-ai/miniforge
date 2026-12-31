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
(ns ai.miniforge.sandbox-lifecycle.action-record-test
  (:require
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-lifecycle.action-journal-checks :as checks]
   [ai.miniforge.sandbox-lifecycle.fence-test :as commands]
   [ai.miniforge.sandbox-lifecycle.inspection-test :as fx]
   [ai.miniforge.sandbox-lifecycle.interface.action-record :as request]
   [clojure.test :refer [deftest is]])
  (:import (java.nio.file Files) (java.nio.file.attribute FileAttribute)
           (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} exercise! [root]
  (let [{:keys [id actor row]} (fx/fixture)
        directory (.getAbsolutePath root)
        db (ledger/file-ledger directory)
        lock (ReentrantLock.)
        reader (atom :allow)
        permission (atom :allow)
        principal (assoc (:principal actor) :principal/kind :human)
        person (random-uuid)
        snapshot (assoc (:snapshot actor) :mapping-revision 1 :controllers {(:principal/id principal) person})
        operator (assoc actor :principal principal :snapshot snapshot :caller "owner" :checker (constantly :allow))
        history (atom [])
        config {:directory directory :expected (store/store-identity! db true) :custody (signing/memory-custody)
                :fence lock :policy-revision 1 :actor operator :plan-digest (apply str (repeat 64 "b"))
                :read! (fn [_ _] @reader) :approve! (fn [_ proposal] (swap! history conj proposal) @permission)}
        reset (commands/command id :sandbox/reset)
        clone (commands/command id :sandbox/clone)
        run! #(request/record! %1 id %2 %3)
        invoke #(run! % row reset)
        changed (update row :revision inc)]
    (is (= :unavailable (invoke config)))
    (.lock lock)
    (try
      (is (= :invalid (run! config row (commands/command id :sandbox/exec))))
      (is (= :invalid (run! config row (assoc-in reset [:body "arguments" "confirm"] false))))
      (is (= :conflict (run! config changed reset)))
      (is (empty? @history))
      (reset! permission :deny)
      (is (= :forbidden (invoke config)))
      (is (empty? (store/entries db)))
      (reset! permission :allow)
      (let [first-id (invoke config)
            again (assoc-in config [:actor :confirm!] (fn [_] (throw (AssertionError.))))
            prior (peek @history)]
        (is (uuid? first-id))
        (is (= first-id (:operation-id prior)))
        (is (= 1 (:attempt prior)))
        (is (uuid? (:correlation prior)))
        (is (= 64 (count (:digest prior))))
        (is (= first-id (run! again changed reset)))
        (is (= first-id (run! again nil (update reset :body #(into {} (reverse %))))))
        (is (= :conflict (run! again row (assoc-in reset [:body "leaseGeneration"] 4))))
        (is (= :conflict (run! again row (assoc-in reset [:body "expectedRevision"] 16))))
        (is (= :not-found (invoke (assoc-in again [:actor :session] (random-uuid)))))
        (is (= :unavailable (invoke (assoc again :custody (signing/memory-custody)))))
        (is (= :unavailable (invoke (assoc again :policy-revision 2))))
        (reset! reader :deny)
        (is (= :not-found (invoke again)))
        (is (= :not-found (run! again row (assoc-in reset [:body "leaseId"] "other"))))
        (reset! reader :indeterminate)
        (is (= :unavailable (invoke again)))
        (reset! reader :allow)
        (is (= 2 (count @history)))
        (let [other (run! config row clone)]
          (is (uuid? other))
          (is (not= first-id other))
          (is (= other (run! again changed clone)))
          (is (= :conflict (run! again row (assoc-in clone [:body "arguments" "destinationProject"] "new")))))
        (is (= 2 (count (store/entries db))))
        (checks/check-journal! config id first-id reset clone row))
      (finally (.unlock lock)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} check-replay-before-revision
  (let [root (.toFile (Files/createTempDirectory "actions-" (make-array FileAttribute 0)))]
    (try (exercise! root)
         (finally (doseq [f (reverse (file-seq root))] (Files/delete (.toPath f)))))))

(comment (check-replay-before-revision))
