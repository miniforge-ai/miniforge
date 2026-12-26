;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-scope.conformance.access
  "How the registry checks ask for credentials, use them, and judge what
   the registry did. No detail holds a credential."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.registry-scope.interface.protocol :as protocol]
   [ai.miniforge.registry-scope.schema :as schema]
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

(def ^{:stratum 0} lifetime-seconds
  "How long a check asks for a credential to last, so that no expiry
   explains a refusal."
  3600)

(def ^{:stratum 0} short-lifetime-seconds
  "How long the expiry check asks for a credential to last. Long enough to
   push with, short enough for a real target to wait out."
  30)

(defn ^{:stratum 0} repositories
  "Two repositories of the run `credential` is for, one of them nested."
  [{:credential/keys [prefix]}]
  [(str prefix "app") (str prefix "group/tool")])

(defn ^{:stratum 0} on-host
  "`repository` under the same name on another registry, `host`."
  [repository host]
  (str host (subs repository (str/index-of repository "/"))))

(defn ^{:stratum 0} unowned
  "Repositories just outside `credential`'s prefix, which no run owns: one
   whose name begins with the prefix's text, the tenant's own level, and
   the registry's top level. Each holds an id of the run or its tenant, so
   an image that the registry already has is at none of them."
  [{:credential/keys [prefix]}]
  (let [parts (str/split prefix #"/")]
    (mapv #(str/join "/" %) [(conj (pop parts) (str (peek parts) "0") "app")
                             (conj (pop parts) "app")
                             [(first parts) (peek parts)]])))

(def ^{:private true :stratum 0} near-end
  "How far from its end a secret is altered: base64 text can decode to the
   same bytes when only its last character changes."
  4)

(defn- ^{:stratum 0} altered
  "`secret` with the character at `i` changed, so its length stays the same."
  [secret i]
  (str (subs secret 0 i) (if (= \0 (nth secret i)) \1 \0) (subs secret (inc i))))

(defn ^{:stratum 0} in-time?
  "Whether `credential` ends no later than `scope` asked."
  [credential scope]
  (not (.isAfter ^Instant (:credential/expires-at credential) (:scope/expires-at scope))))

(defn ^{:stratum 0} host
  "The host that `registry` gives. It may ask the registry, so a check
   calls this once, before the lifetime of any credential starts."
  [registry]
  (:registry/host (protocol/probe registry)))

(defn ^{:stratum 0} run-prefix?
  "Whether `credential`'s prefix is that of the run `scope` names on `host`."
  [host credential scope]
  (= (:credential/prefix credential) (schema/run-prefix host scope)))

(def ^{:stratum 0} not-the-runs
  "What a check finds when `issued` gives it no credentials to push with."
  [false {:run-prefix? false}])

(defn ^{:stratum 0} revocation-status
  "What revoking `credential` answered, or `:revocation/unknown` for an
   answer the port does not have, which may quote the credential."
  [registry credential]
  (get #{:applied :uncertain}
       (:revocation/status (protocol/revoke! registry (:credential/id credential)))
       :revocation/unknown))

(defn ^{:stratum 0} refused-scope?
  "True when `answer` is the anomaly for a scope that cannot be used."
  [answer]
  (and (anomaly/anomaly? answer) (= :invalid-input (:anomaly/type answer))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} scope
  "A scope for a new run of a new tenant, but for what `given` holds."
  ([] (scope {}))
  ([given]
   (merge {:scope/tenant-id (random-uuid)
           :scope/run-id (random-uuid)
           :scope/expires-at (.plusSeconds (Instant/now) lifetime-seconds)}
          given)))

(defn ^{:stratum 1} issued
  "The credentials that `registry` gives for `scopes`, in order. Nil when
   one is not for its own run on `host`: what it pushes could replace an
   image that the registry held before the checks."
  [registry host scopes]
  (let [credentials (mapv (partial protocol/issue! registry) scopes)]
    (when (every? true? (map (partial run-prefix? host) credentials scopes))
      credentials)))

(defn ^{:stratum 1} false-credentials
  "Credentials the registry did not give: `credential` with another secret,
   that of `other` included when it is not the same."
  [{:credential/keys [secret] :as credential} other]
  (let [anothers (:credential/secret other)]
    (update-vals (cond-> {:secret/first-altered (altered secret 0)
                          :secret/end-altered (altered secret (max 0 (- (count secret) near-end)))
                          :secret/longer (str secret "0")
                          :secret/empty ""}
                   (not= secret anothers) (assoc :secret/anothers anothers))
                 #(assoc credential :credential/secret %))))

(def ^{:stratum 1} denied
  "`attempts` on a repository the registry refuses."
  [refused refused])

(defn ^{:stratum 1} attempts
  "What pushing to and then pulling `repository` with `credential` gave, or
   `:access/unknown` for an answer that is neither outcome."
  [{:keys [push! pull]} credential repository]
  (mapv #(get #{granted refused} (% credential repository) :access/unknown) [push! pull]))

(def ^{:stratum 1} allowed
  "`own-access` of a credential that works."
  [[granted granted] [granted granted]])

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} shut-out
  "`own-access` of a credential that does not."
  [denied denied])

(defn ^{:stratum 2} own-access
  "`attempts` with `credential` on each of its own repositories, or of
   `owner`'s, another credential."
  ([target credential] (own-access target credential credential))
  ([target credential owner]
   (mapv #(attempts target credential %) (repositories owner))))

(comment
  (unowned {:credential/prefix "registry.invalid/t/r/"}))
