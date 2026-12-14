;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.runtime-signing.conformance-test
  (:require
   [ai.miniforge.runtime-signing.conformance.checks :as checks]
   [ai.miniforge.runtime-signing.fixtures :as fixtures]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.runtime-signing.interface.protocol :as protocol]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} every-check
  #{:check/sign-verify-roundtrip :check/false-signatures-refused
    :check/other-key-refused :check/key-export-refused
    :check/signing-as-other-refused})

(def ^{:stratum 0} own-key-checks
  "The checks that need a custody whose own signature verifies."
  #{:check/sign-verify-roundtrip :check/false-signatures-refused
    :check/key-export-refused :check/signing-as-other-refused})

(defn- ^{:stratum 0} outcomes
  "The check ids `make-target` gets, by outcome."
  [make-target]
  (update-vals (group-by :check/outcome (signing/run-conformance {:make-target make-target}))
               #(set (map :check/id %))))

(defn- ^{:stratum 0} detail [make-target id]
  (->> (signing/run-conformance {:make-target make-target})
       (some #(when (= id (:check/id %)) (:check/detail %)))))

(defn- ^{:stratum 0} named
  "`custody`, giving `own` as its key id and `signed` as the key id on its
   signatures, which it still verifies."
  [custody own signed]
  (reify protocol/KeyCustody
    (key-id [_] own)
    (sign [_ payload] (assoc (protocol/sign custody payload) :signature/key-id signed))
    (verify [_ payload claimed]
      (protocol/verify custody payload
                       (cond-> claimed
                         (= signed (:signature/key-id claimed)) (assoc :signature/key-id (protocol/key-id custody)))))))

(defn- ^{:stratum 0} verifying
  "A target over one key. Its custody verifies a claim when `accepts?`,
   given the custody and the claim, does."
  [accepts?]
  (let [own (signing/memory-custody)]
    (assoc (fixtures/memory-target) :open
           (constantly (fixtures/answering own (fn [real _ claimed] (or real (boolean (accepts? own claimed)))))))))

(defn- ^{:stratum 0} signing-as
  "`custody`, whose signature of a payload is `(sign payload)`."
  [custody sign]
  (reify protocol/KeyCustody
    (key-id [_] (protocol/key-id custody))
    (sign [_ payload] (sign payload))
    (verify [_ payload claimed] (protocol/verify custody payload claimed))))

(defn- ^{:stratum 0} genuine?
  "True when `custody` signed the checks' payload as `claimed`."
  [custody claimed]
  (protocol/verify custody checks/payload claimed))

(defn- ^{:stratum 0} comparing
  "A target over one key whose custody compares only the characters of a
   value that `part` picks, and its length."
  [part]
  (let [own (signing/memory-custody)
        seen (juxt :signature/key-id (comp count :signature/value) (comp part :signature/value))]
    (assoc (fixtures/memory-target) :open
           (constantly (fixtures/answering own (fn [_ payload claimed]
                                                 (and (map? claimed) (= (seen (protocol/sign own payload)) (seen claimed)))))))))

(defn- ^{:stratum 0} reopened-as
  "A target over one key, which opens `(f custody)` after a restart."
  [f]
  (let [own (signing/memory-custody)
        custodies (atom [own (f own)])]
    (assoc (fixtures/memory-target) :open #(ffirst (swap-vals! custodies rest)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} conforming-custodies-pass-every-check-test
  (testing "given the local key file, or a key in memory → every check passes"
    (is (= {:check/passed every-check} (outcomes fixtures/file-target)))
    (is (= {:check/passed every-check} (outcomes fixtures/memory-target)))))

(deftest ^{:stratum 1} every-false-claim-is-tried-test
  (is (= {:claim/first-altered false :claim/middle-altered false :claim/last-altered false
          :claim/cut-short false :claim/empty-value false :claim/no-value false
          :claim/other-key-id false :claim/no-key-id false :claim/not-a-map false
          :claim/missing false :claim/same-length-payload false :claim/longer-payload false}
         (detail fixtures/memory-target :check/false-signatures-refused))))

(deftest ^{:stratum 1} a-check-without-its-hook-is-unrun-test
  (is (= {:check/passed #{:check/sign-verify-roundtrip :check/false-signatures-refused}
          :check/unrun #{:check/other-key-refused :check/key-export-refused :check/signing-as-other-refused}}
         (outcomes #(select-keys (fixtures/memory-target) [:open])))))

(deftest ^{:stratum 1} a-refusal-without-a-key-is-not-a-pass-test
  (testing "given a custody that signs under a blank key id → the access checks fail, since there was no usable key to refuse"
    (let [target #(assoc (fixtures/memory-target) :open (constantly (named (signing/memory-custody) "" "")))]
      (is (= every-check (:check/failed (outcomes target)))))))

(deftest ^{:stratum 1} evidence-holds-no-secret-test
  (testing "given a target that gives up its key, or throws it → no detail quotes it"
    (let [leaky #(assoc (fixtures/memory-target) :export! (constantly "SECRET"))
          thrown #(assoc (fixtures/memory-target) :export! (fn [_] (throw (ex-info "SECRET" {}))))]
      (is (= {:signed? true :refused? false} (detail leaky :check/key-export-refused)))
      (is (= {:thrown "clojure.lang.ExceptionInfo"} (detail thrown :check/key-export-refused)))
      (is (not (str/includes? (pr-str (signing/run-conformance {:make-target thrown})) "SECRET"))))))

(deftest ^{:stratum 1} each-broken-custody-fails-its-check-test
  (doseq [[broken make-target failed]
          [["a new key on each open" #(assoc (fixtures/memory-target) :open signing/memory-custody) #{:check/sign-verify-roundtrip}]
           ["every signature verifies"
            #(fixtures/memory-target (constantly true))
            #{:check/false-signatures-refused :check/other-key-refused}]
           ["a restart changes the key and keeps its id, and the new custody verifies both"
            #(reopened-as (fn [own]
                            (fixtures/answering (named (signing/memory-custody) (protocol/key-id own) (protocol/key-id own))
                                                (fn [real payload claimed] (or real (protocol/verify own payload claimed))))))
            #{:check/sign-verify-roundtrip}]
           ["the key id is enough"
            #(verifying (fn [own claimed] (= (protocol/key-id own) (:signature/key-id claimed))))
            #{:check/false-signatures-refused :check/other-key-refused}]
           ["any key id will do"
            #(verifying (fn [own claimed] (and (:signature/key-id claimed)
                                               (genuine? own (assoc claimed :signature/key-id (protocol/key-id own))))))
            #{:check/false-signatures-refused}]
           ["the end of a value is not compared" #(comparing (partial take 60)) #{:check/false-signatures-refused}]
           ["the start of a value is not compared" #(comparing (partial drop 4)) #{:check/false-signatures-refused}]
           ["the middle of a value is not compared" #(comparing (juxt (partial take 30) (partial take-last 30)))
            #{:check/false-signatures-refused}]
           ["any payload will do" #(verifying genuine?) #{:check/false-signatures-refused}]
           ["it signs only the length of a payload"
            #(let [own (signing/memory-custody)
                   length (fn [payload] (byte-array [(count payload)]))]
               (assoc (fixtures/memory-target) :open
                      (constantly (reify protocol/KeyCustody
                                    (key-id [_] (protocol/key-id own))
                                    (sign [_ payload] (protocol/sign own (length payload)))
                                    (verify [_ payload claimed] (protocol/verify own (length payload) claimed))))))
            #{:check/false-signatures-refused}]
           ["it signs once and gives that signature for every payload"
            #(let [own (signing/memory-custody)
                   once (protocol/sign own checks/payload)]
               (assoc (fixtures/memory-target) :open (constantly (signing-as own (constantly once)))))
            #{:check/sign-verify-roundtrip}]
           ["it makes its signatures up"
            #(let [own (signing/memory-custody)]
               (assoc (fixtures/memory-target) :open
                      (constantly (signing-as own (fn [_] {:signature/key-id (protocol/key-id own)
                                                           :signature/value (str/join (repeat 64 "0"))})))))
            own-key-checks]
           ["it does not sign after a restart" #(reopened-as (fn [own] (named own (protocol/key-id own) nil)))
            #{:check/sign-verify-roundtrip}]
           ["it does not verify after a restart" #(reopened-as (fn [own] (fixtures/answering own (constantly false))))
            #{:check/sign-verify-roundtrip}]
           ["a truthy answer that is not true"
            #(fixtures/memory-target (fn [real _ _] (if real :yes false)))
            own-key-checks]
           ["an anomaly where false is due"
            #(fixtures/memory-target fixtures/unverified)
            #{:check/false-signatures-refused :check/other-key-refused}]
           ["the custody's key id is not the one on its signatures"
            #(let [own (signing/memory-custody)]
               (assoc (fixtures/memory-target) :open (constantly (named own "another" (protocol/key-id own)))))
            own-key-checks]
           ["the other custody's key id is blank"
            #(assoc (fixtures/memory-target) :open-other (constantly (named (signing/memory-custody) "" "")))
            #{:check/other-key-refused}]
           ["the other custody does not verify its own signature"
            #(assoc (fixtures/memory-target) :open-other
                    (constantly (fixtures/answering (signing/memory-custody) (constantly false))))
            #{:check/other-key-refused}]
           ["the other custody names a key it does not sign with"
            #(let [other (signing/memory-custody)]
               (assoc (fixtures/memory-target) :open-other (constantly (named other "another" (protocol/key-id other)))))
            #{:check/other-key-refused}]
           ["two keys have one id"
            #(let [same-id (fn [] (named (signing/memory-custody) "id" "id"))]
               (assoc (fixtures/memory-target) :open (constantly (same-id)) :open-other same-id))
            #{:check/other-key-refused}]
           ["the key can be read" #(assoc (fixtures/memory-target) :export! (constantly "key")) #{:check/key-export-refused}]
           ["another identity can sign" #(assoc (fixtures/memory-target) :sign-as-other! (constantly {}))
            #{:check/signing-as-other-refused}]
           ["it throws" #(throw (ex-info "down" {})) every-check]]]
    (testing broken
      (is (= failed (:check/failed (outcomes make-target)))))))
