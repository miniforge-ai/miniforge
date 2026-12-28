;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.effect-transaction.current-commit-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.effect-transaction.envelope-signature :as envelope-signature]
            [ai.miniforge.effect-transaction.fixtures :as fixture]
            [ai.miniforge.effect-transaction.interface :as fx]
            [ai.miniforge.effect-transaction.record :as record]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.runtime-signing.interface :as signing]
            [clojure.test :refer [deftest is testing]])
  (:import [java.io File]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} capture-success!
  [received t]
  (swap! received conj t)
  {:effect/outcome :succeeded :effect/observed (:effect/proposal t)})

(defn- ^{:stratum 0} current-grant
  [grants id]
  (get @grants id))

(defn- ^{:stratum 0} read-clock
  [order]
  (swap! order conj :clock)
  fixture/now)

(defn- ^{:stratum 0} read-grant
  [order g id]
  (swap! order conj [:grant id])
  g)

(defn- ^{:stratum 0} capture-durable!
  [dir received t]
  (swap! received conj [t (fx/read-record dir (:effect/id t))])
  {:effect/outcome :succeeded})

(defn- ^{:stratum 0} throw-effect!
  [_t]
  (fixture/throw-exception! "response lost"))

(defn- ^{:stratum 0} throw-port!
  [& _args]
  (fixture/throw-exception! "port unavailable"))

(defn- ^{:stratum 0} competing-commit!
  [dir t g _id]
  (fx/commit! dir t g {} fixture/now fixture/succeed!)
  g)

(deftest ^{:stratum 0} malformed-runtime-functions-are-input-anomalies-test
  (doseq [ports [[nil identity identity] [identity :clock identity]
                 [identity identity {}]]]
    (let [arguments (concat [(fixture/tmp-dir) (random-uuid)] ports)]
      (is (= :invalid-input (:anomaly/type (apply fx/commit-current! arguments)))))))

(deftest ^{:stratum 0} signing-outage-leaves-durable-intent-retryable-test
  (let [dir (fixture/tmp-dir)
        {g :grant t :transaction} (fixture/merge-case! dir)
        id (random-uuid)
        opts {:effect-id id :effect-class (:effect/class t) :grant-id (:grant/id g)
              :envelope-id (:effect/envelope-id t) :envelope (:effect/envelope t)
              :proposal (:effect/proposal t)}
        not-a-directory (File. ^String dir "not-a-directory")
        out-of-reach (signing/file-custody (File. not-a-directory "runtime-signing.key"))
        outage? #(= :unavailable (:anomaly/type %))
        admit! (fn [claim!] (claim! g (constantly true)))
        clock (constantly fixture/now)]
    (spit not-a-directory "")
    (with-redefs [signing/runtime-custody (constantly out-of-reach)]
      (is (outage? (grant/check-signature g)))
      (is (outage? (envelope-signature/check-binding t)))
      (is (outage? (envelope-signature/bind t true)))
      (is (outage? (fx/save-signed-proposal! dir nil opts fixture/now)))
      (is (nil? (fx/read-record dir id)))
      (is (outage? (fx/commit-guarded! dir t clock admit! (fn [_] (fixture/succeed!)))))
      (is (= t (fx/read-record dir (:effect/id t)))))
    (is (= :succeeded (:effect/state (fx/commit-guarded! dir t clock admit! (fn [_] (fixture/succeed!))))))))

(deftest ^{:stratum 0} legacy-grant-expiry-can-admit-a-timed-model-claim-test
  (doseq [permit [true {:admission/expires-at (.plusSeconds fixture/now 25)}]]
    (let [dir (fixture/tmp-dir)
          {g :grant t :transaction} (fixture/merge-case! dir)
          dated (update g :grant/expires-at #(java.util.Date/from %))
          admit! (fn [claim!] (claim! dated (constantly permit)))]
      (is (= :succeeded
             (:effect/state (fx/commit-guarded! dir t (constantly fixture/now) admit!
                                                (fn [_] (fixture/succeed!)))))))))

(deftest ^{:stratum 0} thrown-admission-before-claim-propagates
  (let [dir (fixture/tmp-dir)
        {t :transaction} (fixture/merge-case! dir)
        failure (ex-info "fixture failed before claiming" {})
        result (try
                 (fx/commit-guarded! dir t (constantly fixture/now)
                                     (fn [_] (throw failure))
                                     (fn [_] (throw (AssertionError. "effect should not run"))))
                 (catch Exception e e))]
    (is (identical? failure result))
    (is (= :proposed (:effect/state (fx/read-record dir (:effect/id t)))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} unconfirmed-claim-cannot-reach-the-provider-test
  (doseq [confirm-settlement? [true false]]
    (let [dir (fixture/tmp-dir)
          {g :grant t :transaction} (fixture/merge-case! dir)
          received (atom [])
          outage (anomaly/anomaly :fault "fixture claim confirmation failed" {})
          confirm! durability/confirm!
          confirmations (atom 0)
          admit! (fn [claim!] (claim! g (constantly true)))]
      (with-redefs [durability/confirm! (fn [file]
                                          (if (and (> (swap! confirmations inc) 1) confirm-settlement?)
                                            (confirm! file)
                                            outage))]
        (let [result (fx/commit-guarded! dir t (constantly fixture/now) admit!
                                         (partial capture-success! received))]
          (is (= (:effect/id t) (:effect/id result)))
          (is (= (if confirm-settlement? :failed :unknown-outcome) (:effect/state result)))))
      (is (= 2 @confirmations))
      (is (empty? @received))
      (is (= :failed (:effect/state (fx/read-record dir (:effect/id t))))))))

(deftest ^{:stratum 1} exact-grant-expiry-leaves-the-proposal-unclaimed-test
  (let [dir (fixture/tmp-dir)
        {g :grant t :transaction} (fixture/merge-case! dir)
        received (atom [])
        admit! (fn [claim!] (claim! g (constantly true)))]
    (is (= :unauthorized
           (:anomaly/type (fx/commit-guarded! dir t (constantly (:grant/expires-at g)) admit!
                                              (partial capture-success! received)))))
    (is (empty? @received))
    (is (= :proposed (:effect/state (fx/read-record dir (:effect/id t)))))))

(deftest ^{:stratum 1} missing-claim-return-settles-without-delivering
  (doseq [refused [false nil (anomaly/anomaly :unavailable "fixture admission failed after the claim" {})]]
    (let [dir (fixture/tmp-dir)
          {g :grant t :transaction} (fixture/merge-case! dir)
          calls (atom [])
          admit! (fn [claim!] (claim! g (constantly true)) refused)
          result (fx/commit-guarded! dir t (constantly fixture/now) admit! (partial capture-success! calls))]
      (is (= (:effect/id t) (:effect/id result)))
      (is (= :failed (:effect/state result)))
      (is (= result (fx/read-record dir (:effect/id t))))
      (is (empty? @calls)))))

(deftest ^{:stratum 1} thrown-admission-after-claim-settles-unsent-and-preserves-interruption
  (let [dir (fixture/tmp-dir)
        {g :grant t :transaction} (fixture/merge-case! dir)
        calls (atom [])
        failure (InterruptedException. "fixture interrupted after claiming")
        admit! (fn [claim!] (claim! g (constantly true)) (throw failure))]
    (try
      (let [result (fx/commit-guarded! dir t (constantly fixture/now) admit! (partial capture-success! calls))]
        (is (Thread/interrupted))
        (is (= (:effect/id t) (:effect/id result)))
        (is (= :failed (:effect/state result)))
        (is (= result (fx/read-record dir (:effect/id t))))
        (is (empty? @calls)))
      (finally (Thread/interrupted)))))

(deftest ^{:stratum 1} expiry-during-claim-confirmation-fences-delivery-test
  (let [dir (fixture/tmp-dir)
        {g :grant t :transaction} (fixture/merge-case! dir)
        seen (atom [])
        now (atom fixture/now)
        confirm! durability/confirm!
        admit! (fn [claim!] (claim! g (constantly true)))]
    (with-redefs [durability/confirm! (fn [file]
                                        (let [confirmed (confirm! file)]
                                          (reset! now fixture/much-later)
                                          confirmed))]
      (is (= :failed (:effect/state (fx/commit-guarded! dir t #(deref now) admit!
                                                        (partial capture-success! seen))))))
    (is (empty? @seen))
    (is (= :failed (:effect/state (fx/read-record dir (:effect/id t)))))))

(deftest ^{:stratum 1} failed-settlement-reports-unknown-for-the-claimed-effect-test
  (let [dir (fixture/tmp-dir)
        {g :grant t :transaction} (fixture/merge-case! dir)
        received (atom [])
        advance! record/advance!
        outage (anomaly/anomaly :fault "fixture settlement write failed" {})
        admit! (fn [claim!] (claim! g (constantly true)))]
    (with-redefs [record/advance! (fn [root expected changes now]
                                    (if (= :committing (:effect/state expected))
                                      outage
                                      (advance! root expected changes now)))]
      (is (= {:effect/id (:effect/id t) :effect/state :unknown-outcome}
             (fx/commit-guarded! dir t (constantly fixture/now) admit! (partial capture-success! received)))))
    (is (= 1 (count @received)))
    (is (= :committing (:effect/state (fx/read-record dir (:effect/id t)))))))

(deftest ^{:stratum 1} unconfirmed-settlement-reports-the-retained-effect-id-test
  (let [dir (fixture/tmp-dir)
        {g :grant t :transaction} (fixture/merge-case! dir)
        confirm! durability/confirm!
        checked (atom 0)
        received (atom [])
        outage (anomaly/anomaly :fault "fixture settlement confirmation failed" {})
        admit! (fn [claim!] (claim! g (constantly true)))]
    (with-redefs [durability/confirm! (fn [file]
                                        (if (= 2 (swap! checked inc))
                                          outage
                                          (confirm! file)))]
      (is (= {:effect/id (:effect/id t) :effect/state :unknown-outcome}
             (fx/commit-guarded! dir t (constantly fixture/now) admit! (partial capture-success! received)))))
    (is (= 1 (count @received)))))

(deftest ^{:stratum 1} exact-claimed-record-reaches-executor-test
  (let [dir (fixture/tmp-dir)
        {g :grant t :transaction} (fixture/merge-case! dir)
        order (atom [])
        received (atom [])
        done (fx/commit-current! dir (:effect/id t)
                                 (partial read-grant order g)
                                 (partial read-clock order)
                                 (partial capture-durable! dir received))
        claimed (ffirst @received)]
    (is (= [[:grant (:grant/id g)] :clock] @order))
    (is (= :succeeded (:effect/state done)))
    (is (= 1 (count @received)))
    (is (apply = (first @received)))
    (is (= :committing (:effect/state claimed)))
    (is (= :granted (:effect/authority claimed)))
    (is (= (:effect/proposal t) (:effect/proposal claimed)))
    (is (= (:effect/envelope-id t) (:effect/envelope-id claimed)))))

(deftest ^{:stratum 1} current-revocation-and-expiry-deny-test
  (doseq [reason [:revoked :expired :scope :count]]
    (let [dir (fixture/tmp-dir)
          {g :grant t :transaction} (fixture/merge-case! dir)
          grants (atom {(:grant/id g) g})
          lookup (partial current-grant grants)
          clock (if (= :expired reason) fixture/much-later fixture/now)
          received (atom [])]
      (case reason
        :revoked (swap! grants update (:grant/id g) grant/revoke :revocation/operator fixture/now)
        :scope (swap! grants assoc-in [(:grant/id g) :grant/scope :pr/number] 99)
        :count (swap! grants assoc-in [(:grant/id g) :grant/constraints :constraint/max-count] 0)
        :expired nil)
      (let [done (fx/commit-current! dir (:effect/id t) lookup
                                     (constantly clock) (partial capture-success! received))]
        (is (= :failed (:effect/state done)) (name reason))
        (is (empty? @received))
        (is (= done (fx/read-record dir (:effect/id t))))))))

(deftest ^{:stratum 1} invalid-authority-never-claims-test
  (doseq [value [nil {} :authority/unenforced]]
    (let [dir (fixture/tmp-dir)
          {t :transaction} (fixture/merge-case! dir)
          received (atom [])
          result (fx/commit-current! dir (:effect/id t) (constantly value)
                                     (constantly fixture/now) (partial capture-success! received))]
      (is (anomaly/anomaly? result))
      (is (empty? @received))
      (is (= t (fx/read-record dir (:effect/id t)))))))

(deftest ^{:stratum 1} unavailable-runtime-ports-preserve-intent-test
  (let [unavailable (anomaly/anomaly :unavailable "offline" {})]
    (doseq [lookup-fails? [true false]
            failed-port [throw-port! (constantly unavailable) (constantly nil)]]
      (let [dir (fixture/tmp-dir)
            {g :grant t :transaction} (fixture/merge-case! dir)
            lookup (if lookup-fails? failed-port (constantly g))
            clock (if lookup-fails? (constantly fixture/now) failed-port)
            received (atom [])
            result (fx/commit-current! dir (:effect/id t) lookup clock
                                       (partial capture-success! received))]
        (is (anomaly/anomaly? result))
        (is (empty? @received))
        (is (= t (fx/read-record dir (:effect/id t))))))))

(deftest ^{:stratum 1} wrong-authority-identity-or-class-is-refused-test
  (doseq [field [:grant/id :grant/effect-class]]
    (let [dir (fixture/tmp-dir)
          {g :grant t :transaction} (fixture/merge-case! dir)
          value (if (= field :grant/id) (random-uuid) :effect/deploy)
          other (assoc g field value)
          received (atom [])
          result (fx/commit-current! dir (:effect/id t) (constantly other)
                                     (constantly fixture/now) (partial capture-success! received))]
      (is (= :conflict (:anomaly/type result)))
      (is (empty? @received))
      (is (= t (fx/read-record dir (:effect/id t)))))))

(deftest ^{:stratum 1} duplicate-attempt-does-not-reexecute-test
  (let [dir (fixture/tmp-dir)
        {g :grant t :transaction} (fixture/merge-case! dir)
        received (atom [])
        commit! (partial fx/commit-current! dir (:effect/id t) (constantly g)
                         (constantly fixture/now) (partial capture-success! received))]
    (is (= :succeeded (:effect/state (commit!))))
    (is (anomaly/anomaly? (commit!)))
    (is (= 1 (count @received)))))

(deftest ^{:stratum 1} claim-race-refuses-the-losing-consumer-test
  (let [dir (fixture/tmp-dir)
        {g :grant t :transaction} (fixture/merge-case! dir)
        received (atom [])
        lookup (partial competing-commit! dir t g)
        result (fx/commit-current! dir (:effect/id t) lookup
                                   (constantly fixture/now) (partial capture-success! received))]
    (is (= :conflict (:anomaly/type result)))
    (is (empty? @received))
    (is (= :succeeded (:effect/state (fx/read-record dir (:effect/id t)))))))

(deftest ^{:stratum 1} uncertain-effect-stays-unknown-test
  (doseq [effect! [throw-effect! (constantly nil) (constantly {:unexpected true})]]
    (let [dir (fixture/tmp-dir)
          {g :grant t :transaction} (fixture/merge-case! dir)
          commit! (partial fx/commit-current! dir (:effect/id t) (constantly g)
                           (constantly fixture/now) effect!)
          done (commit!)]
      (is (= :unknown-outcome (:effect/state done)))
      (is (= done (fx/read-record dir (:effect/id t))))
      (is (anomaly/anomaly? (commit!))))))

(deftest ^{:stratum 1} invalid-boundary-inputs-do-not-call-runtime-test
  (doseq [args [[nil (random-uuid)] ["" (random-uuid)] [" " (random-uuid)]
                [(File. "") (random-uuid)]
                [(fixture/tmp-dir) nil] [(fixture/tmp-dir) {:effect/id (random-uuid)}]]]
    (testing (pr-str args)
      (is (= :invalid-input
             (:anomaly/type (apply fx/commit-current! (concat args [throw-port! throw-port! throw-port!]))))))))

(deftest ^{:stratum 1} absent-effect-does-not-read-runtime-test
  (let [result (fx/commit-current! (fixture/tmp-dir) (random-uuid)
                                   throw-port! throw-port! throw-port!)]
    (is (= :anomalies.effect-transaction/not-found (:anomaly/subtype result)))))

(deftest ^{:stratum 1} delegated-grants-fail-closed-test
  (let [dir (fixture/tmp-dir)
        {g :grant t :transaction} (fixture/merge-case! dir)
        delegated (assoc g :grant/parent-id (random-uuid))
        received (atom [])
        result (fx/commit-current! dir (:effect/id t) (constantly delegated)
                                   (constantly fixture/now) (partial capture-success! received))]
    (is (= :failed (:effect/state result)))
    (is (empty? @received))))

(comment
  (clojure.test/run-tests 'ai.miniforge.effect-transaction.current-commit-test))
