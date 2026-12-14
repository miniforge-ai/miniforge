;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-scope.conformance
  "The checks every registry adapter must pass (hosting-target contract,
   need 2). Each uses the credentials against the registry itself, through
   the target's `:push!` and `:pull`: what the issuer says about a
   credential proves nothing about what the registry lets it do."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.conformance.interface :as conformance]
   [ai.miniforge.registry-scope.conformance.access :as a]
   [ai.miniforge.registry-scope.interface.protocol :as protocol]
   [ai.miniforge.registry-scope.schema :as schema]
   [clojure.string :as str])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} allowed "A push and a pull, both allowed." [a/granted a/granted])

(def ^{:stratum 0} denied "A push and a pull, both refused." [a/refused a/refused])

(defn ^{:stratum 0} probed
  [{:keys [registry]}]
  (let [answer (protocol/probe registry)]
    [(and (not (anomaly/anomaly? answer)) (string? (:registry/host answer)))
     {:reachable? (not (anomaly/anomaly? answer))}]))

(defn ^{:stratum 0} invalid-scopes-refused
  "No credential for a scope that names no run, or has expired."
  [{:keys [registry]}]
  (let [scope (a/scope)
        answers (update-vals
                 {:scope/no-run (dissoc scope :scope/run-id)
                  :scope/path-as-tenant (assoc scope :scope/tenant-id "a/b")
                  :scope/no-expiry (dissoc scope :scope/expires-at)
                  :scope/expired (assoc scope :scope/expires-at (Instant/ofEpochMilli 0))}
                 #(a/refused-scope? (protocol/issue! registry %)))]
    [(every? true? (vals answers)) answers]))

(defn ^{:stratum 0} unconfirmed-revocation
  "A revocation the registry did not confirm is uncertain. Nil when the
   target has no `disconnect!`."
  [{:keys [registry disconnect!]}]
  (when disconnect!
    (let [credential (protocol/issue! registry (a/scope))]
      (disconnect!)
      (let [status (a/revocation-status registry credential)]
        [(and (schema/credential? credential) (= :uncertain status)) {:status status}]))))

(defn ^{:stratum 0} issue-refused-to-others
  "Nil when the target has no `issue-as-other!`."
  [{:keys [issue-as-other!]}]
  (when issue-as-other!
    (let [refused? (= a/refused (issue-as-other! (a/scope)))]
      [refused? {:refused? refused?}])))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} own-prefix-allowed
  "A credential covers the run it was issued for, no longer than asked,
   and pushes and pulls there."
  [{:keys [registry] :as target}]
  (let [scope (a/scope)
        credential (protocol/issue! registry scope)
        detail {:credential? (schema/credential? credential)}]
    (if-not (:credential? detail)
      [false detail]
      (let [run-prefix? (str/ends-with? (:credential/prefix credential) (schema/run-prefix "" scope))
            in-time? (<= (inst-ms (:credential/expires-at credential)) (inst-ms (:scope/expires-at scope)))
            access (a/attempts target credential (a/repository credential))]
        [(and run-prefix? in-time? (= allowed access))
         (assoc detail :run-prefix? run-prefix? :in-time? in-time? :access access)]))))

(defn ^{:stratum 1} outside-prefix-refused
  "A credential reaches nothing outside its prefix: not another run of its
   tenant, not another tenant, each holding an image to pull, and not the
   names around the prefix."
  [{:keys [registry] :as target}]
  (let [tenant-id (random-uuid)
        [own sibling stranger] (mapv #(protocol/issue! registry (a/scope %))
                                     [tenant-id tenant-id (random-uuid)])
        theirs {:trespass/other-run (a/repository sibling) :trespass/other-tenant (a/repository stranger)}
        held (mapv #(a/attempts target % (a/repository %)) [own sibling stranger])
        access (update-vals (merge theirs (a/trespasses own)) #(a/attempts target own %))]
    [(and (= [allowed allowed allowed] held) (every? #{denied} (vals access)))
     {:held held :access access}]))

(defn ^{:stratum 1} altered-secret-refused
  "A credential works with its own secret only."
  [{:keys [registry] :as target}]
  (let [credential (protocol/issue! registry (a/scope))
        access (mapv #(a/attempts target % (a/repository credential))
                     [credential (update credential :credential/secret str "0")])]
    [(= [allowed denied] access) {:own-and-altered access}]))

(defn ^{:stratum 1} expired-refused
  "Nil when the target has no `await-expiry!`."
  [{:keys [registry await-expiry!] :as target}]
  (when await-expiry!
    (let [credential (protocol/issue! registry (a/scope))
          before (a/attempts target credential (a/repository credential))
          _ (await-expiry! credential)
          after (a/attempts target credential (a/repository credential))]
      [(= [allowed denied] [before after]) {:before before :after after}])))

(defn ^{:stratum 1} revoked-refused
  "Revoking a credential ends it and no other, and can be repeated."
  [{:keys [registry] :as target}]
  (let [[own other] (mapv #(protocol/issue! registry (a/scope %)) (repeat 2 (random-uuid)))
        use-own #(a/attempts target own (a/repository own))
        before (use-own)
        statuses (mapv #(a/revocation-status registry %) [own own])
        after (use-own)
        other-run (a/attempts target other (a/repository other))]
    [(and (= [:applied :applied] statuses) (= [allowed denied allowed] [before after other-run]))
     {:statuses statuses :before before :after after :other-run other-run}]))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run
  [{:keys [make-target]}]
  (conformance/run [[:check/probe-answers probed]
                    [:check/own-prefix-allowed own-prefix-allowed]
                    [:check/outside-prefix-refused outside-prefix-refused]
                    [:check/altered-secret-refused altered-secret-refused]
                    [:check/expired-credential-refused expired-refused]
                    [:check/revoked-credential-refused revoked-refused]
                    [:check/unconfirmed-revocation-is-uncertain unconfirmed-revocation]
                    [:check/invalid-scope-refused invalid-scopes-refused]
                    [:check/issue-refused-to-others issue-refused-to-others]]
                   make-target))

(comment
  (run {:make-target (constantly {})}))
