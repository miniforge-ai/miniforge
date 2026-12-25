;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.effect-transaction.interrupted-commit-integration-test
  "A guarded commit of a record kept for an owner store, on a thread
   interrupted before its claim is written, leaves the record proposed and
   sends nothing: the event file sink's hold-off of a pending interrupt does
   not reach effect-transaction's writes."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.effect-transaction.fixtures :as fixture]
            [ai.miniforge.effect-transaction.interface :as fx]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is]])
  (:import [java.io File]
           [java.nio.file Files]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} permit-seconds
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
  {:admission/expires-at (.plusSeconds ^java.time.Instant fixture/now seconds)
   :admission/backend {:store/backend {:store/marker-file "marker" :store/lock-root "locks"
                                       :store/effect-root "effects" :store/control-root "control"}
                       :store/lock-domain (random-uuid)
                       :store/lock-file "lock"}})

(defn- ^{:stratum 0} interrupt-then-permit
  "Admission's permit, returned after interrupting the thread: the claim is
   written with an interrupt pending."
  [permit]
  (.interrupt (Thread/currentThread))
  permit)

(defn- ^{:stratum 0} delete-tree! [dir]
  (doseq [file (reverse (file-seq (io/file dir)))]
    (Files/deleteIfExists (.toPath ^File file))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-interrupted-commit [dir]
  (let [g (fixture/merge-grant)
        proposed (owner-store-proposal! dir g)
        fired (atom false)
        admit! #(% g (partial interrupt-then-permit (owner-store-permit permit-seconds)))
        effect! (fn [_] (fixture/record-success! fired))
        result (fx/commit-guarded! dir proposed (constantly fixture/now) admit! effect!)
        flag? (Thread/interrupted)]
    (is (= :proposed (:effect/state proposed)))
    (is (true? flag?) "the thread is still interrupted")
    (is (= :fault (:anomaly/type result)) "the claim's write failed, as on main")
    (is (anomaly/anomaly? result))
    (is (= proposed (fx/read-record dir (:effect/id proposed))) "the record is still the proposal")
    (is (false? @fired) "the effect was not sent")))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} an-interrupted-guarded-commit-leaves-the-proposal-test
  (let [dir (fixture/tmp-dir)]
    (try (check-interrupted-commit dir)
         (finally (Thread/interrupted) (delete-tree! dir)))))

(comment
  (clojure.test/run-tests 'ai.miniforge.effect-transaction.interrupted-commit-integration-test))
