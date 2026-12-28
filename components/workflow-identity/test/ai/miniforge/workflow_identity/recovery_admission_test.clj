;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow-identity.recovery-admission-test
  (:require [ai.miniforge.ledger-store.interface.protocol :as ledger]
            [ai.miniforge.workflow-identity.generation-test :as generation]
            [ai.miniforge.workflow-identity.interface :as identity]
            [ai.miniforge.workflow-identity.interface.generations :as generations]
            [ai.miniforge.workflow-identity.interface.recovery :as recovery]
            [ai.miniforge.workflow-identity.registration :as registration]
            [ai.miniforge.workflow-identity.registration-test :as fixture]
            [clojure.test :refer [deftest is use-fixtures]]))

(use-fixtures :each fixture/isolated)

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} approval [owner selection]
  (assoc (select-keys owner [:workflow/id :workflow/identity-digest])
         :authorization/id "operator-approval" :destination/id (random-uuid)
         :checkpoint/digest (get-in selection [:reference :checkpoint/digest])))

(defn- ^{:stratum 0} host [controller disk actor permit selection used]
  (assoc controller
         :read-checkpoint! (fn [_] @disk)
         :recovery-permit (fn [id principal]
                            (when (and (= actor principal) (= id (:authorization/id permit))) permit))
         :authorize? (fn [action claims approved principal]
                       (and (= :recover action) (= actor principal) (= permit approved)
                            (= (:workflow/id permit) (:workflow/id claims))))
         :safe-recovery? (fn [principal approved source current]
                           (and (= actor principal) (= permit approved) (= 6 (count (:snapshots source)))
                                (= selection (:selection current)) (= [0] (vec (get-in current [:files "snapshot"])))))
         :consume-recovery! (fn [principal approved current]
                              (and (= [actor permit selection] [principal approved current])
                                   (compare-and-set! used false true)))))

(defn- ^{:stratum 0} recover [controller]
  (recovery/recover! controller "operator-approval" :operator))

(defn- ^{:stratum 0} interrupted [target field]
  (let [calls (atom 0)]
    (update target field (fn [port]
                           (fn [& args]
                             (when (= 1 (swap! calls inc))
                               (apply port args)))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} scenario []
  (let [{:keys [controller owner draft files disk publish!] :as setup} (generation/fixture)
        selection (generations/commit! controller owner :checkpoint/absent draft files publish!)
        permit (approval owner selection)
        used (atom false)]
    (is (some? selection))
    (assoc setup :permit permit :used used :selection selection
           :target (host controller disk :operator permit selection used))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} terminal-recovery-uses-a-distinct-subject-and-preserves-claims
  (let [{:keys [target permit id used selection load!]} (scenario)
        original (:identity (identity/load-admission target id))
        destination (:destination/id permit)
        result (recover target)
        claims (assoc (:identity/claims original) :workflow/id destination
                      :identity/recovery-of (dissoc permit :destination/id))]
    (is (true? @used))
    (is (= claims (:identity/claims result)))
    (is (= result (:identity (identity/load-admission target destination))))
    (is (= original (:identity (identity/load-admission target id))))
    (is (= selection (:selection (load!))))
    (is (nil? (recover target)))
    (is (nil? (registration/register! target (assoc claims :workflow/id (random-uuid)))))
    (is (nil? (identity/admit! target claims :admit)))))

(deftest ^{:stratum 2} an-authorization-must-resolve-to-the-authenticated-current-source
  (let [{:keys [target used permit id]} (scenario)
        different (apply str (repeat 64 "0"))]
    (is (nil? (recovery/recover! target "operator-approval" :other)))
    (is (nil? (recovery/recover! target permit :operator)))
    (doseq [field [:qualified-target? :read-snapshot :safe-recovery? :read-checkpoint!
                   :authorize? :consume-recovery! :recovery-permit]]
      (is (nil? (recover (dissoc target field))) (name field)))
    (doseq [change [{:authorization/id "wrong"} {:workflow/id (random-uuid)}
                    {:destination/id id} {:execution/mode :local}
                    {:workflow/identity-digest different} {:checkpoint/digest different}]]
      (is (nil? (recover (assoc target :recovery-permit (constantly (merge permit change))
                                :authorize? (constantly true) :safe-recovery? (constantly true)
                                :consume-recovery! (fn [& _] (reset! used true)))))))
    (is (nil? (recover (assoc target :safe-recovery? (constantly {:unavailable true})))))
    (is (nil? (recover (assoc target :authorize? (constantly false)))))
    (is (false? @used))
    (is (some? (recover target)))))

(deftest ^{:stratum 2} a-superseded-approval-cannot-follow-the-latest-checkpoint
  (let [{:keys [controller owner selection draft files publish! target used]} (scenario)
        newer (generations/commit! controller owner selection draft files publish!)]
    (is (some? newer))
    (is (not= (:reference selection) (:reference newer)))
    (is (nil? (recover (assoc target :safe-recovery? (constantly true)
                              :consume-recovery! (fn [& _] (reset! used true))))))
    (is (false? @used))))

(deftest ^{:stratum 2} recovery-loss-after-reservation-cannot-reuse-the-destination
  (doseq [field [:recovery-permit :safe-recovery? :authorize? :read-checkpoint! :consume-recovery!]]
    (let [{:keys [target permit used]} (scenario)
          destination (:destination/id permit)
          changed (if (= :consume-recovery! field)
                    (assoc target field (constantly {:uncertain true}))
                    (interrupted target field))]
      (is (nil? (recover changed)) (name field))
      (is (false? @used))
      (is (nil? (identity/load-admission target destination)))
      (is (= 1 (:ledger/revision (ledger/read-entry (:store target) [:workflow/identity destination]))))
      (is (nil? (recover target)))
      (is (false? @used)))))

(comment ::new-subject)
