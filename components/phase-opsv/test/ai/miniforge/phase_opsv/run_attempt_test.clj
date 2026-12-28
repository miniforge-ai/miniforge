;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.run-attempt-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.phase-opsv.interface :as phase]
            [ai.miniforge.phase-opsv.pr-fixtures :as clock]
            [ai.miniforge.phase-opsv.run-attempt :as attempt]
            [ai.miniforge.phase-opsv.run-control :as control]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} digest (format "%064x" 1))

(defn- ^{:stratum 0} ready! [] (constantly ::started))

(defn- ^{:stratum 0} unexpected! [] (throw (AssertionError.)))

(defn- ^{:stratum 0} owner [id identity-digest]
  {:workflow/id id :workflow/identity-digest identity-digest
   :workflow/attempt-id (random-uuid) :authority/fence-generation 1})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} claim! [root owner stopped? prepare!]
  (is (= ::root root))
  (is (= digest (:workflow/identity-digest owner)))
  (let [start! (prepare!)]
    (if @stopped? ::closed (start!))))

(defn- ^{:stratum 1} register! [supervisor id abort!]
  (phase/register-attempt-control! supervisor ::root (owner id digest) "unused" abort!))

(deftest ^{:stratum 1} test-late-registration-remains-reachable-only-by-the-same-host-and-owner
  (let [supervisor (phase/create-run-supervisor)
        id (random-uuid)
        attempt (owner id digest)
        claimed (atom unexpected!)
        lookup phase/retained-attempt-control
        find! #(lookup supervisor ::root attempt "unused")]
    (with-redefs [grant/with-run-attempt! (fn [_ _ _ prepare!] (reset! claimed (prepare!)) ::lost)]
      (is (= ::lost (phase/register-attempt-control! supervisor ::root attempt "unused" unexpected!))))
    (is (anomaly/anomaly? (find!)))
    (let [original (@claimed)
          recovered (find!)]
      (is (identical? (:fence original) (:fence recovered)))
      (doseq [other [(lookup (phase/create-run-supervisor) ::root attempt "unused")
                     (lookup supervisor ::other attempt "unused")
                     (lookup supervisor ::root (owner id digest) "unused")
                     (lookup supervisor ::root attempt "different")]]
        (is (anomaly/anomaly? other)))
      (is (= :locally-fenced (phase/fence-attempt-control! (:control recovered) id digest))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-full-stop-closes-both-paths-without-cleanup-and-survives-retirement
  (with-redefs [grant/with-run-attempt! claim!]
    (let [supervisor (phase/create-run-supervisor)
          id (random-uuid)
          aborts (atom 0)
          handle (:control (register! supervisor id #(do (swap! aborts inc) true)))
          peer (:control (register! supervisor (random-uuid) (constantly true)))
          stop! #(phase/fence-attempt-control! handle id digest)]
      (is (anomaly/anomaly? (phase/fence-attempt-control! handle (random-uuid) digest)))
      (is (anomaly/anomaly? (phase/fence-attempt-control! handle id (format "%064x" 2))))
      (is (= ::started (attempt/forward! handle ready!)))
      (is (= ::closed (attempt/recovery! handle #(do (is (= :locally-fenced (stop!))) unexpected!))))
      (is (= :locally-fenced (stop!)))
      (is (zero? @aborts))
      (is (= ::closed (attempt/forward! handle ready!)))
      (is (anomaly/anomaly? (control/track-recovery! handle unexpected!)))
      (is (= ::started (attempt/forward! peer ready!)))
      (is (:retired? (phase/retire-run-control! handle clock/now)))
      (is (anomaly/anomaly? (attempt/recovery! handle unexpected!)))
      (is (anomaly/anomaly? (register! supervisor id (constantly true)))))))

(deftest ^{:stratum 2} test-cancellation-closes-forward-before-cleanup-but-not-recovery
  (with-redefs [grant/with-run-attempt! claim!]
    (let [supervisor (phase/create-run-supervisor)
          peer (:control (register! supervisor (random-uuid) (constantly true)))
          abort! #(do (is (= ::closed (attempt/forward! peer ready!))) true)
          handle (:control (register! supervisor (random-uuid) abort!))
          stop! #(phase/stop-supervised-runs! supervisor clock/now)]
      (is (= ::closed (attempt/forward! handle #(do (stop!) unexpected!))))
      (is (= ::started (attempt/recovery! handle ready!))))))

(deftest ^{:stratum 2} test-retirement-and-claimed-recovery-cannot-both-win
  (with-redefs [grant/with-run-attempt! claim!]
    (let [handle (:control (register! (phase/create-run-supervisor) (random-uuid) (constantly true)))
          retire! #(phase/retire-run-control! handle clock/now)
          during (attempt/recovery! handle (constantly retire!))]
      (is (= 1 (:recovery-in-flight during)))
      (is (false? (:retired? during)))
      (let [claimed (atom unexpected!)]
        (with-redefs [grant/with-run-attempt! (fn [_ _ _ prepare!] (reset! claimed (prepare!)) ::lost)]
          (is (= ::lost (attempt/recovery! handle (constantly unexpected!)))))
        (is (:retired? (retire!)))
        (is (anomaly/anomaly? (@claimed)))))))

(comment (clojure.test/run-tests 'ai.miniforge.phase-opsv.run-attempt-test))
