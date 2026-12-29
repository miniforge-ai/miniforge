;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.effect-transaction.interrupted-commit-integration-test
  "A guarded commit of a record kept for an owner store, on a thread
   interrupted before its claim is written, leaves the record proposed and
   sends nothing, as on main. effect-transaction does not use the event file
   sink; this fails if a pending interrupt is held off in file-durability's
   writers instead, which would let the claim be written."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.effect-transaction.fixtures :as fixture]
            [ai.miniforge.effect-transaction.interface :as fx]
            [ai.miniforge.interrupt-test-support :as support]
            [babashka.fs :as fs]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^:private ^{:stratum 0} permit-seconds
  "How long the fixture's admission permit lasts past the fixture clock: long
   enough that only the interrupt can stop the commit."
  25)

(defn- ^{:stratum 0} owner-store-proposal!
  "Save a signed proposal, kept for an owner store, for the effect `g` grants."
  [dir g]
  (let [envelope (fx/sign-envelope {:envelope/id (random-uuid) :envelope/decision :allow})]
    (fx/save-signed-proposal! dir nil {:effect-id (get-in g [:grant/scope :effect/id])
                                       :effect-class :effect/merge
                                       :grant-id (:grant/id g)
                                       :envelope-id (:envelope/id envelope)
                                       :envelope envelope
                                       :proposal fixture/merge-proposal
                                       :owner-store-id (random-uuid)}
                              fixture/now)))

(defn- ^{:stratum 0} owner-store-permit
  "An admission permit for a record kept for an owner store, lasting
   `seconds` past the fixture clock."
  [seconds]
  (let [expires-at (.plusSeconds ^java.time.Instant fixture/now seconds)
        store {:store/marker-file "marker" :store/lock-root "locks"
               :store/effect-root "effects" :store/control-root "control"}
        lock-domain (random-uuid)]
    {:admission/expires-at expires-at
     :admission/backend {:store/backend store :store/lock-domain lock-domain :store/lock-file "lock"}}))

(defn- ^{:stratum 0} interrupt-then-permit
  "Admission's permit, returned after interrupting the thread: the claim is
   written with an interrupt pending."
  [permit]
  (.interrupt (Thread/currentThread))
  permit)

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-interrupted-commit [dir]
  (let [g (fixture/merge-grant)
        proposed (owner-store-proposal! dir g)
        fired (atom false)
        admit! #(% g (partial interrupt-then-permit (owner-store-permit permit-seconds)))
        effect! (fn [_] (fixture/record-success! fired))
        commit! (partial fx/commit-guarded! dir proposed (constantly fixture/now) admit! effect!)
        [result flag?] (support/outcome-and-flag (constantly nil) commit!)]
    (is (= :proposed (:effect/state proposed)))
    (is (true? flag?) "the thread is still interrupted")
    (is (= :fault (:anomaly/type result)) "the claim's write failed, as on main")
    (is (anomaly/anomaly? result))
    (is (= proposed (fx/read-record dir (:effect/id proposed))) "the record is still the proposal")
    (is (false? @fired) "the effect was not sent")))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} an-interrupted-guarded-commit-leaves-the-proposal-test
  (fs/with-temp-dir [dir {:prefix "mf-interrupted-commit-"}]
    (check-interrupted-commit (str dir))))

(comment
  (clojure.test/run-tests 'ai.miniforge.effect-transaction.interrupted-commit-integration-test))
