;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-scope.memory
  "A registry held in memory, for tests and fake-backed runs. It keeps both
   halves of a real one: the issuer behind the port, and the registry that
   checks a credential on each push and pull."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.registry-scope.interface.protocol :as protocol]
   [ai.miniforge.registry-scope.messages :as msg]
   [ai.miniforge.registry-scope.schema :as schema]
   [clojure.string :as str])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} host
  "A host no resolver answers for (RFC 6761)."
  "registry.invalid")

(defn- ^{:stratum 0} before? [^Instant now expires-at]
  (< (.toEpochMilli now) (inst-ms expires-at)))

(defn ^{:stratum 0} disconnect!
  "Make the registry unreachable for its issuer."
  [{:keys [state]}]
  (swap! state assoc :down? true))

(defn- ^{:stratum 0} unreachable [host]
  (anomaly/anomaly :unavailable (msg/t :registry/unreachable) {:registry/host host}))

(defn- ^{:stratum 0} new-credential [host scope]
  {:credential/id (str (random-uuid))
   :credential/prefix (schema/run-prefix host scope)
   :credential/username (str "run-" (:scope/run-id scope))
   :credential/secret (str (random-uuid) (random-uuid))
   :credential/expires-at (:scope/expires-at scope)})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} allows?
  "True when the registry lets `credential` use `repository` now."
  [{:keys [state clock]} credential repository]
  (let [known (get-in @state [:credentials (:credential/id credential)])]
    (and (some? known)
         (= known credential)
         (before? (clock) (:credential/expires-at known))
         (str/starts-with? repository (:credential/prefix known)))))

(defrecord ^{:stratum 1} MemoryRegistry [host state clock]
  protocol/RegistryScope
  (issue! [_ scope]
    (cond
      (not (and (schema/scope? scope) (before? (clock) (:scope/expires-at scope))))
      (anomaly/anomaly :invalid-input (msg/t :scope/invalid) {})

      (:down? @state) (unreachable host)

      :else (let [credential (new-credential host scope)]
              (swap! state assoc-in [:credentials (:credential/id credential)] credential)
              credential)))
  (revoke! [_ credential-id]
    (if (:down? @state)
      {:revocation/status :uncertain}
      (do (swap! state update :credentials dissoc credential-id)
          {:revocation/status :applied})))
  (probe [_]
    (if (:down? @state) (unreachable host) {:registry/host host})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} create
  "An empty registry that reads the time from `clock`, a function that
   returns an Instant."
  [clock]
  (->MemoryRegistry host (atom {}) clock))

(comment
  (protocol/probe (create #(Instant/now))))
