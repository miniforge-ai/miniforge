;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.workflow-identity.recovery-test
  (:require [ai.miniforge.runtime-signing.interface :as signing]
            [ai.miniforge.workflow-identity.interface :as identity]
            [ai.miniforge.workflow-identity.seal :as seal]
            [ai.miniforge.workflow-identity.seal-test :as vectors]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} attestation [controller claims]
  (let [signed (identity/issue controller vectors/issued-at claims)]
    (is (some? signed))
    {:trusted {:controller controller :subject (vectors/expected signed)} :identity signed}))

(defn- ^{:stratum 0} controller []
  {:issuer "recovery-fixture" :custody (signing/memory-custody)})

(defn- ^{:stratum 0} verify [source destination authorization]
  (let [trusted {:source (:trusted source) :destination (:trusted destination) :authorization authorization}]
    (identity/verified-checkpoint-recovery-claims trusted (:identity source) (:identity destination))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} scenario []
  (let [claims (vectors/fixture-claims)
        source (attestation (controller) claims)
        authorization {:authorization/id (str (random-uuid)) :checkpoint/digest (vectors/hex (byte-array 32))}
        lineage (merge (select-keys (get-in source [:trusted :subject]) [:workflow/id :workflow/identity-digest]) authorization)
        fresh (assoc claims :workflow/id (random-uuid) :identity/recovery-of lineage
                     :execution/allowed-runtime-classes #{:k8s})]
    {:source source :authorization authorization :fresh fresh :destination (attestation (controller) fresh)}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} verification-stops-at-the-first-refusal
  (let [{:keys [source destination authorization]} (scenario)
        seen (atom [])
        refuse! (fn [_ _ envelope] (swap! seen conj envelope) nil)]
    (with-redefs [seal/verified-claims refuse!]
      (is (nil? (verify source destination {})))
      (is (empty? @seen))
      (is (nil? (verify source destination authorization)))
      (is (= [(:identity source)] @seen)))))

(deftest ^{:stratum 2} exact-protected-lineage-allows-a-narrower-runtime-set
  (let [{:keys [source destination authorization fresh]} (scenario)]
    (is (= fresh (verify source destination authorization)))
    (doseq [field [:authorization/id :checkpoint/digest]]
      (is (nil? (verify source destination (dissoc authorization field)))))
    (is (nil? (verify source destination (assoc authorization :authorization/id (str (random-uuid))))))
    (is (nil? (verify source destination (assoc authorization :checkpoint/digest (:policy/digest fresh)))))
    (doseq [path [[:identity :identity/signature] [:trusted :subject :workflow/identity-digest]]]
      (is (nil? (verify (assoc-in source path (:policy/digest fresh)) destination authorization)))
      (is (nil? (verify source (assoc-in destination path (:policy/digest fresh)) authorization))))))

(deftest ^{:stratum 2} even-valid-signatures-cannot-substitute-a-source-or-widen-access
  (let [{:keys [source destination authorization fresh]} (scenario)
        reissue (partial attestation (get-in destination [:trusted :controller]))
        changed (:checkpoint/digest authorization)]
    (doseq [claims [(dissoc fresh :identity/recovery-of)
                    (update fresh :identity/recovery-of dissoc :checkpoint/digest)
                    (assoc-in fresh [:identity/recovery-of :workflow/id] (random-uuid))
                    (assoc-in fresh [:identity/recovery-of :workflow/identity-digest] changed)
                    (assoc fresh :principal/id (random-uuid))
                    (assoc fresh :tenant/id (random-uuid))
                    (assoc fresh :execution/constraints-digest changed)
                    (assoc fresh :workflow/intent-digest changed)
                    (assoc fresh :policy/digest changed)
                    (assoc fresh :execution/allowed-runtime-classes #{:vm :k8s})
                    (assoc fresh :execution/mode :local :execution/isolation :host
                           :execution/allowed-runtime-classes #{:worktree})]]
      (is (nil? (verify source (reissue claims) authorization))))))

(comment (clojure.test/run-tests 'ai.miniforge.workflow-identity.recovery-test))
