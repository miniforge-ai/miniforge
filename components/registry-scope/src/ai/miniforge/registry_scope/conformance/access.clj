;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-scope.conformance.access
  "How the registry checks ask for credentials, use them, and judge what
   the registry did. No detail holds a credential."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.registry-scope.interface.protocol :as protocol]
   [clojure.string :as str])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} granted
  "What an access hook returns when the registry allowed the attempt."
  :access/granted)

(def ^{:stratum 0} refused
  "What an access hook returns when the registry refused the attempt."
  :access/refused)

(def ^{:stratum 0} credential-seconds
  "How long the checks ask for a credential to last. Long enough to push
   with, short enough for a real target to wait out."
  30)

(defn ^{:stratum 0} repository
  "A repository of the run `credential` is for."
  [credential]
  (str (:credential/prefix credential) "app"))

(defn ^{:stratum 0} trespasses
  "Repositories just outside `credential`'s prefix, which no run owns: one
   whose name begins with the prefix's text, the tenant's own level, and
   the registry's top level."
  [{:credential/keys [prefix]}]
  (let [parts (str/split prefix #"/")]
    {:trespass/longer-run-name (str (str/join "/" parts) "0/app")
     :trespass/tenant-level (str (str/join "/" (butlast parts)) "/app")
     :trespass/top-level (str (first parts) "/app")}))

(defn ^{:stratum 0} revocation-status
  [registry credential]
  (:revocation/status (protocol/revoke! registry (:credential/id credential))))

(defn ^{:stratum 0} refused-scope?
  "True when `answer` is the anomaly for a scope that cannot be used."
  [answer]
  (and (anomaly/anomaly? answer) (= :invalid-input (:anomaly/type answer))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} outcomes #{granted refused})

(defn ^{:stratum 1} scope
  "A scope for a run of `tenant-id`, a new tenant unless given."
  ([] (scope (random-uuid)))
  ([tenant-id]
   {:scope/tenant-id tenant-id
    :scope/run-id (random-uuid)
    :scope/expires-at (.plusSeconds (Instant/now) credential-seconds)}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} attempts
  "What pushing to and then pulling `repository` with `credential` gave, or
   `:access/unknown` for an answer that is neither outcome."
  [{:keys [push! pull]} credential repository]
  (mapv #(get outcomes (% credential repository) :access/unknown) [push! pull]))

(comment
  (trespasses {:credential/prefix "registry.invalid/t/r/"}))
