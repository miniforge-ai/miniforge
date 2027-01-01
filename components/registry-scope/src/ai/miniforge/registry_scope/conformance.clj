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
   [ai.miniforge.registry-scope.schema :as schema])
  (:import
   [java.time Instant]
   [java.util Date]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} probed
  [{:keys [registry]}]
  (let [answer (protocol/probe registry)]
    [(and (not (anomaly/anomaly? answer)) (string? (:registry/host answer)))
     {:reachable? (not (anomaly/anomaly? answer))}]))

(defn ^{:stratum 0} invalid-scopes-refused
  "No credential for a scope that names no run, has expired, or gives an
   expiry that whoever holds it can change."
  [{:keys [registry]}]
  (let [scope (a/scope)
        answers (update-vals
                 {:scope/no-run (dissoc scope :scope/run-id)
                  :scope/path-as-tenant (assoc scope :scope/tenant-id "a/b")
                  :scope/no-expiry (dissoc scope :scope/expires-at)
                  :scope/changeable-expiry (update scope :scope/expires-at #(Date/from %))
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
  "Another identity gets no credential for a run, whether or not miniforge
   has one for it. Nil when the target has no `issue-as-other!`."
  [{:keys [registry issue-as-other!]}]
  (when issue-as-other!
    (let [scope (a/scope)
          before (issue-as-other! scope)
          issued? (schema/credential? (protocol/issue! registry scope))
          refused (mapv (partial = a/refused) [before (issue-as-other! scope)])]
      [(and issued? (every? true? refused)) {:issued? issued? :refused refused}])))

(defn ^{:stratum 0} own-prefix-allowed
  "A credential covers the run it was issued for, no longer than asked,
   and pushes and pulls there. One for another prefix is not used."
  [{:keys [registry] :as target}]
  (let [host (a/host registry)
        scope (a/scope)
        credential (protocol/issue! registry scope)
        detail {:credential? (schema/credential? credential)}]
    (if-not (:credential? detail)
      [false detail]
      (let [run-prefix? (a/run-prefix? host credential scope)
            in-time? (a/in-time? credential scope)
            access (when run-prefix? (a/own-access target credential))]
        [(and in-time? (= a/allowed access))
         (assoc detail :run-prefix? run-prefix? :in-time? in-time? :access access)]))))

(defn ^{:stratum 0} outside-prefix-refused
  "A credential reaches no other run, each holding an image to pull: not
   one of its tenant, nor one of another tenant, even with the same run id.
   It still works after, so nothing else explains the refusals."
  [{:keys [registry] :as target}]
  (let [scope (a/scope)
        trespasses {:trespass/other-run (a/scope (select-keys scope [:scope/tenant-id]))
                    :trespass/same-run-id (a/scope (select-keys scope [:scope/run-id]))
                    :trespass/other-tenant (a/scope)}]
    (if-let [[own & credentials] (a/issued registry (a/host registry) (cons scope (vals trespasses)))]
      (let [others (zipmap (keys trespasses) credentials)
            held (update-vals others #(a/own-access target %))
            access (update-vals others #(a/own-access target own %))
            after (a/own-access target own)]
        [(and (every? #{a/allowed} (cons after (vals held))) (every? #{a/shut-out} (vals access)))
         {:held held :access access :after after}])
      a/not-the-runs)))

(defn ^{:stratum 0} altered-secret-refused
  "A credential works with no secret but its own, for the images it has
   pushed, and for no prefix but its own, though it claims that of a run
   which holds images. It still works after these are tried."
  [{:keys [registry] :as target}]
  (if-let [[own other :as issued] (a/issued registry (a/host registry) [(a/scope) (a/scope)])]
    (let [held (mapv #(a/own-access target %) issued)
          claiming (assoc own :credential/prefix (:credential/prefix other))
          altered (update-vals (assoc (a/false-credentials own other) :prefix/anothers claiming) #(a/own-access target %))
          after (a/own-access target own)]
      [(and (every? #{a/allowed} (cons after held)) (every? #{a/shut-out} (vals altered)))
       {:held held :altered altered :after after}])
    a/not-the-runs))

(defn- ^{:stratum 0} refused-at
  "Whether a credential that works is refused at each repository `places`
   gives for it, and still works after. The registry's owner puts an image
   in each first: a registry may refuse a missing one and not another."
  [{:keys [registry seed!] :as target} places]
  (if-let [[own] (a/issued registry (a/host registry) [(a/scope)])]
    (let [before (a/own-access target own)
          seeded (mapv #(= a/granted (seed! %)) (places own))
          access (mapv #(a/attempts target own %) (places own))
          after (a/own-access target own)]
      [(and (= a/allowed before after) (every? true? seeded) (every? #{a/denied} access))
       {:before before :seeded seeded :access access :after after}])
    a/not-the-runs))

(defn ^{:stratum 0} expired-refused
  "A short-lived credential lasts no longer than asked and ends at its
   expiry, when the registry still takes a new one. One that lasts longer
   fails at once, and is not waited out. Nil when the target has no
   `await-expiry!`."
  [{:keys [registry await-expiry!] :as target}]
  (when await-expiry!
    (let [host (a/host registry)
          scope (a/scope {:scope/expires-at (.plusSeconds (Instant/now) a/short-lifetime-seconds)})
          [credential] (a/issued registry host [scope])]
      (cond
        (nil? credential) a/not-the-runs
        (not (a/in-time? credential scope)) [false {:in-time? false}]
        :else (let [before (a/own-access target credential)
                    _ (await-expiry! credential)
                    after (a/own-access target credential)
                    new (some->> (a/issued registry host [(a/scope)]) first (a/own-access target))]
                [(= [a/allowed a/shut-out a/allowed] [before after new])
                 {:in-time? true :before before :after after :new new}])))))

(defn ^{:stratum 0} revoked-refused
  "Revoking a credential ends it at once and no other, not even another of
   its run, and can be repeated. It is refused before its expiry, which
   would explain a refusal."
  [{:keys [registry] :as target}]
  (if-let [[own twin] (a/issued registry (a/host registry) (repeat 2 (a/scope)))]
    (let [before (a/own-access target own)
          revocations (vec (repeatedly 2 #(vector (a/revocation-status registry own) (a/own-access target own))))
          unexpired? (.isBefore (Instant/now) (:credential/expires-at own))
          twin-access (a/own-access target twin)]
      [(and unexpired? (= a/allowed before twin-access) (every? #{[:applied a/shut-out]} revocations))
       {:unexpired? unexpired? :before before :revocations revocations :twin twin-access}])
    a/not-the-runs))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} unowned-names-refused
  "A credential is refused at the names around its prefix, which no run
   owns. Nil when the target has no `seed!`."
  [{:keys [seed!] :as target}]
  (when seed! (refused-at target a/unowned)))

(defn ^{:stratum 1} other-host-refused
  "A credential is refused at its own repositories' names on another
   registry. Nil when the target has no `:other-host` or no `seed!`."
  [{:keys [seed! other-host] :as target}]
  (when (and seed! other-host)
    (refused-at target (fn [own] (map #(a/on-host % other-host) (a/repositories own))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run
  [{:keys [make-target]}]
  (conformance/run [[:check/probe-answers probed]
                    [:check/own-prefix-allowed own-prefix-allowed]
                    [:check/outside-prefix-refused outside-prefix-refused]
                    [:check/unowned-names-refused unowned-names-refused]
                    [:check/other-host-refused other-host-refused]
                    [:check/altered-secret-refused altered-secret-refused]
                    [:check/expired-credential-refused expired-refused]
                    [:check/revoked-credential-refused revoked-refused]
                    [:check/unconfirmed-revocation-is-uncertain unconfirmed-revocation]
                    [:check/invalid-scope-refused invalid-scopes-refused]
                    [:check/issue-refused-to-others issue-refused-to-others]]
                   make-target))

(comment
  (run {:make-target (constantly {})}))
