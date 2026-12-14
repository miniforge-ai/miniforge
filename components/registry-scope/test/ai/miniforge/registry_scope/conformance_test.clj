;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-scope.conformance-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.registry-scope.interface :as sut]
   [ai.miniforge.registry-scope.interface.protocol :as protocol]
   [ai.miniforge.registry-scope.memory :as memory]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} every-check
  #{:check/probe-answers :check/own-prefix-allowed :check/outside-prefix-refused
    :check/altered-secret-refused :check/expired-credential-refused :check/revoked-credential-refused
    :check/unconfirmed-revocation-is-uncertain :check/invalid-scope-refused
    :check/issue-refused-to-others})

(def ^{:stratum 0} refusal-checks
  "The checks in which a registry must refuse a push and a pull."
  #{:check/outside-prefix-refused :check/altered-secret-refused
    :check/expired-credential-refused :check/revoked-credential-refused})

(defn- ^{:stratum 0} access [allowed?]
  (if allowed? sut/access-granted sut/access-refused))

(defn- ^{:stratum 0} answering
  "`target`, whose registry is asked for `(ask scope)` and whose `issue!`,
   `revoke!` and `probe` answers pass through the functions of those names."
  [target {:keys [ask issue revoke probe]
           :or {ask identity issue identity revoke identity probe identity}}]
  (update target :registry
          (fn [registry]
            (reify protocol/RegistryScope
              (issue! [_ scope] (issue (protocol/issue! registry (ask scope))))
              (revoke! [_ id] (revoke (protocol/revoke! registry id)))
              (probe [_] (probe (protocol/probe registry)))))))

(defn- ^{:stratum 0} also-allowing
  "`target`, whose registry also allows a push or pull that `also?` does,
   given the credential and the repository."
  [target also?]
  (let [widened (fn [use!] #(if (also? %1 %2) sut/access-granted (use! %1 %2)))]
    (-> target (update :push! widened) (update :pull widened))))

(defn- ^{:stratum 0} another-run
  "Whether `repository` is another run's, and `same-tenant?` says whether of
   the credential's own tenant."
  [same-tenant?]
  (fn [{:credential/keys [prefix]} repository]
    (let [[_ tenant run] (str/split prefix #"/")
          [_ its-tenant its-run] (re-matches #"[^/]+/([^/]{36})/([^/]{36})/app" repository)]
      (and (some? its-run) (not= run its-run) (= same-tenant? (= tenant its-tenant))))))

(defn- ^{:stratum 0} later [scope seconds]
  (update scope :scope/expires-at (fn [^Instant at] (some-> at (.plusSeconds seconds)))))

(defn- ^{:stratum 0} outcomes [make-target]
  (update-vals (group-by :check/outcome (sut/run-conformance {:make-target make-target}))
               #(set (map :check/id %))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} target
  "A conforming target over a registry in memory, whose clock its
   `:await-expiry!` moves."
  []
  (let [now (atom (Instant/now))
        registry (memory/create #(deref now))
        use! #(access (memory/allows? registry %1 %2))]
    {:registry registry
     :push! use!
     :pull use!
     :await-expiry! #(reset! now (:credential/expires-at %))
     :disconnect! #(memory/disconnect! registry)
     :issue-as-other! (constantly sut/access-refused)}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} the-fake-passes-every-check-test
  (is (= {:check/passed every-check} (outcomes target))))

(deftest ^{:stratum 2} each-broken-registry-fails-its-checks-test
  (doseq [[broken make-target failed]
          [["allows anything"
            #(assoc (target) :push! (constantly sut/access-granted) :pull (constantly sut/access-granted))
            refusal-checks]
           ["refuses everything"
            #(assoc (target) :push! (constantly sut/access-refused) :pull (constantly sut/access-refused))
            (conj refusal-checks :check/own-prefix-allowed)]
           ["reports a network failure for what it refuses"
            #(update (target) :pull (fn [pull] (fn [c r] (get {sut/access-granted sut/access-granted} (pull c r) :timeout))))
            refusal-checks]
           ["matches the prefix without its last slash"
            #(also-allowing (target) (fn [c r] (str/starts-with? r (str/replace (:credential/prefix c) #"/$" ""))))
            refusal-checks]
           ["opens the top level to every credential"
            #(also-allowing (target) (fn [_ r] (= 1 (count (re-seq #"/" r)))))
            #{:check/outside-prefix-refused}]
           ["opens the tenant's level to every credential"
            #(also-allowing (target) (fn [_ r] (= 2 (count (re-seq #"/" r)))))
            #{:check/outside-prefix-refused}]
           ["lets anyone use a live run's prefix"
            #(let [t (target)
                   live (comp (partial map :credential/prefix) vals :credentials deref :state)]
               (also-allowing t (fn [_ r] (some (partial str/starts-with? r) (live (:registry t))))))
            (disj refusal-checks :check/revoked-credential-refused)]
           ["opens a tenant's runs to each other"
            #(also-allowing (target) (another-run true))
            #{:check/outside-prefix-refused}]
           ["opens a run to other tenants"
            #(also-allowing (target) (another-run false))
            #{:check/outside-prefix-refused}]
           ["lets any credential pull any run's images"
            #(assoc (target) :pull (constantly sut/access-granted))
            refusal-checks]
           ["says a revocation applied, and keeps the credential"
            #(let [t (target)]
               (update t :registry (fn [registry]
                                     (reify protocol/RegistryScope
                                       (issue! [_ scope] (protocol/issue! registry scope))
                                       (revoke! [_ _] {:revocation/status :applied})
                                       (probe [_] (protocol/probe registry))))))
            #{:check/revoked-credential-refused :check/unconfirmed-revocation-is-uncertain}]
           ["is never certain of a revocation"
            #(answering (target) {:revoke (constantly {:revocation/status :uncertain})})
            #{:check/revoked-credential-refused}]
           ["ends every credential when one is revoked"
            #(let [t (target)]
               (answering t {:revoke (fn [answer] (swap! (:state (:registry t)) dissoc :credentials) answer)}))
            #{:check/revoked-credential-refused}]
           ["gives a credential that outlasts its scope"
            #(answering (target) {:ask (fn [scope] (later scope 1))})
            #{:check/own-prefix-allowed}]
           ["gives a credential for another run"
            #(answering (target) {:ask (fn [scope] (cond-> scope (:scope/run-id scope) (assoc :scope/run-id (random-uuid))))})
            #{:check/own-prefix-allowed}]
           ["issues for a scope that has expired"
            #(answering (target) {:ask (fn [scope] (cond-> scope (= (Instant/ofEpochMilli 0) (:scope/expires-at scope))
                                                     (assoc :scope/expires-at (.plusSeconds (Instant/now) 60))))})
            #{:check/invalid-scope-refused}]
           ["cannot answer for a scope that is not one"
            #(answering (target) {:issue (fn [c] (if (:credential/id c) c (anomaly/anomaly :unavailable "down" {})))})
            #{:check/invalid-scope-refused}]
           ["issues a credential for any scope"
            #(answering (target) {:issue (fn [c] (if (:credential/id c) c {:credential/id "any"}))})
            #{:check/invalid-scope-refused}]
           ["cannot be reached"
            #(let [t (target)] ((:disconnect! t)) t)
            (disj every-check :check/invalid-scope-refused :check/issue-refused-to-others)]
           ["issues to anyone"
            #(assoc (target) :issue-as-other! (constantly {}))
            #{:check/issue-refused-to-others}]
           ["throws" #(throw (ex-info "down" {})) every-check]]]
    (testing broken
      (is (= failed (:check/failed (outcomes make-target)))))))

(deftest ^{:stratum 2} a-check-without-its-hook-is-unrun-test
  (is (= #{:check/expired-credential-refused :check/unconfirmed-revocation-is-uncertain :check/issue-refused-to-others}
         (:check/unrun (outcomes #(dissoc (target) :await-expiry! :disconnect! :issue-as-other!))))))

(deftest ^{:stratum 2} evidence-holds-no-credential-test
  (testing "given a registry whose every secret is one known text → no result quotes it"
    (let [known #(answering (target) {:issue (fn [c] (cond-> c (:credential/id c) (assoc :credential/secret "SECRET")))})]
      (is (not (str/includes? (pr-str (sut/run-conformance {:make-target known})) "SECRET"))))))
