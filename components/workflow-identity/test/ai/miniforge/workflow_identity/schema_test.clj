;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow-identity.schema-test
  (:require [ai.miniforge.runtime-signing.interface :as signing]
            [ai.miniforge.workflow-identity.interface :as identity]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} example []
  (let [hash-value (apply str (repeat 64 "c"))]
    {:workflow/id (random-uuid) :tenant/id (random-uuid) :principal/id (random-uuid)
     :workflow/definition-id :example :workflow/definition-version "1"
     :workflow/definition-digest hash-value :workflow/spec-digest hash-value
     :workflow/contract-digest hash-value :workflow/intent-digest hash-value
     :authority/root-id "alpha" :execution/mode :governed :execution/isolation :capsule
     :execution/allowed-runtime-classes #{:k8s} :execution/constraints-digest hash-value
     :policy/revision "v1" :policy/digest hash-value}))

(deftest ^{:stratum 0} canonical-bytes-are-strict
  (is (= "1" (String. ^bytes (signing/canonical-bytes 1) "UTF-8")))
  (is (thrown? java.nio.charset.CharacterCodingException (signing/canonical-bytes (str (char 55296))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} closed-claims
  (let [claims (example)
        local (assoc claims :execution/mode :local :execution/isolation :host
                     :execution/allowed-runtime-classes #{:worktree})
        recovery {:workflow/id (random-uuid) :workflow/identity-digest (:policy/digest claims)
                  :authorization/id "authorized-recovery"}]
    (is (identity/claims? claims))
    (is (identity/claims? local))
    (doseq [k (keys claims)]
      (is (not (identity/claims? (dissoc claims k))) (str k)))
    (doseq [override [{:authorization/id "extra"} {:execution/mode :local}
                      {:execution/allowed-runtime-classes #{:kubernetes}}
                      {:execution/allowed-runtime-classes #{:k8s :worktree}}
                      {:execution/allowed-runtime-classes #{}}
                      {:workflow/id "string"} {:policy/revision " "} {:policy/digest "bad"}
                      {:identity/recovery-of (assoc recovery :workflow/id (:workflow/id claims))}
                      {:identity/recovery-of (assoc recovery :checkpoint/digest nil)}]]
      (is (not (identity/claims? (merge claims override))) (str override)))
    (is (identity/claims? (assoc claims :identity/recovery-of recovery)))
    (is (not (identity/claims? (assoc local :execution/allowed-runtime-classes #{:docker}))))))

(comment (example))
