;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.effect-transaction.attempt-test
  (:require
   [ai.miniforge.effect-transaction.fixtures :as fixture]
   [ai.miniforge.effect-transaction.attempt :as attempt]
   [ai.miniforge.effect-transaction.interface :as fx]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} basis [:effect/merge #uuid "00000000-0000-0000-0000-00000000000a" "o/r" 7])

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} propose-attempt! [dir n]
  (fx/propose! dir {:effect-id (fx/attempt-id basis n) :effect-class :effect/merge
                    :grant-id (random-uuid) :envelope-id (random-uuid)
                    :proposal fixture/merge-proposal}
               fixture/now))

(deftest ^{:stratum 1} attempt-ids-are-fixed-by-basis-and-attempt-test
  (is (= (fx/attempt-id basis 0) (fx/attempt-id basis 0)))
  (is (not= (fx/attempt-id basis 0) (fx/attempt-id basis 1)))
  (is (not= (fx/attempt-id basis 0) (fx/attempt-id (assoc basis 3 8) 0))))

(deftest ^{:stratum 1} attempt-id-is-pinned-test
  (is (= #uuid "8984ad63-8fba-3444-b08d-466dde7d7b64" (fx/attempt-id basis 0))
      "records written before the printer bindings were pinned keep their ids"))

(deftest ^{:stratum 1} attempt-id-ignores-caller-printer-bindings-test
  (is (= #uuid "8984ad63-8fba-3444-b08d-466dde7d7b64"
         (binding [*print-readably* false *print-length* 1 *print-level* 1 *print-meta* true
                   *print-namespace-maps* true *print-dup* true]
           ;; Equal to `basis`, but carries metadata and an Integer, which
           ;; *print-meta* and *print-dup* would print differently.
           (fx/attempt-id (with-meta (assoc basis 3 (int 7)) {:origin :resume}) 0)))))

(deftest ^{:stratum 1} attempt-ids-are-every-attempt-of-a-basis-test
  (let [ids (fx/attempt-ids basis)]
    (is (= [(fx/attempt-id basis 0) (fx/attempt-id basis 1)] (take 2 ids)))
    (is (= attempt/max-attempts (count ids) (count (set ids))) "as many as a basis may have, each its own")))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} free-attempt-id-takes-the-first-unrecorded-attempt-test
  (let [dir (fixture/tmp-dir)]
    (is (= (fx/attempt-id basis 0) (fx/free-attempt-id dir basis)))
    (propose-attempt! dir 0)
    (is (= (fx/attempt-id basis 1) (fx/free-attempt-id dir basis))
        "a recorded attempt, whatever its state, is not reused")))
