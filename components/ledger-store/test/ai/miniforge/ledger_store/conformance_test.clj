;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.ledger-store.conformance-test
  (:require
   [ai.miniforge.ledger-store.conformance-fixtures :as fixtures :refer [outcomes target]]
   [ai.miniforge.ledger-store.interface :as sut]
   [ai.miniforge.ledger-store.interface.protocol :as ledger]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} the-memory-ledger-passes-what-it-can-show-test
  (testing "given a store with no storage to reopen or cut off → those checks are unrun, never passed"
    (is (= {:check/passed fixtures/core-checks :check/unrun fixtures/hook-checks}
           (outcomes #(hash-map :store (sut/memory-ledger)))))))

(deftest ^{:stratum 0} a-key-only-read-is-not-listed-test
  (let [asked (atom nil)
        lists-asked #(cond-> % (= [] %) (conj (assoc ledger/absent :ledger/key @asked)))
        via {:read (fn [store k] (reset! asked k) (ledger/read-entry store k))
             :entries (comp lists-asked ledger/entries)}]
    (is (= #{:check/unwritten-key-absent} (:check/failed (outcomes #(target via)))))))
