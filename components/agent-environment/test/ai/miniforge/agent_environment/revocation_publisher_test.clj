;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.agent-environment.revocation-publisher-test
  "Trusted durable revocation against a running process, without live infrastructure."
  (:require
   [ai.miniforge.agent-environment.conformance.fixtures :as fx]
   [ai.miniforge.agent-environment.fake :as fake]
   [ai.miniforge.agent-environment.fake.world :as world]
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.agent-environment.lifecycle.provisioning :as provisioning]
   [ai.miniforge.agent-environment.lifecycle.support :as support]
   [ai.miniforge.agent-environment.revocation-process-fixture :as process]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.execution-grant.interface :as grant]
   [babashka.fs :as fs]
   [clojure.test :refer [deftest is]])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} registered! [w]
  (let [{:keys [a now expires-at run-id dir]} w
        scope {:environment/tenant-id (:acting/tenant-id a)
               :environment/run-id run-id
               :environment/namespace-key? true}]
    (grant/register! dir (grant/issue {:principal (str (:acting/principal-id a)) :effect-class :effect/provision
                                      :scope scope :expires-at expires-at}
                                     now))))

(defn- ^{:stratum 0} stored-world [path]
  (let [provider (env/fake-provider {:fake/capabilities (assoc world/default-capabilities :capabilities/namespace-key? true)})
        w (fx/world provider :isolation/shared-kernel)
        dir (str (fs/real-path path))
        c (env/create-stored-controller dir {:provider provider :clock (constantly (:now w))
                                             :ledger (env/memory-ledger) :persist! fx/memory-persister
                                             :emit! #(swap! (:receipts w) conj %)})]
    (assoc w :dir dir :provider provider :c c)))

(defn- ^{:stratum 0} keyed-request [w]
  (assoc (fx/request w (:a w)) :environment/namespace-key? true))

(defn- ^{:stratum 0} revoke-before-claim! [a id preflight c request]
  (env/revoke-provision-grant! c a id)
  (preflight c request))

(defn- ^{:stratum 0} revoke-during-provision! [id result provision! c a request generation]
  (reset! result (env/revoke-provision-grant! c a id))
  (provision! c a request generation))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} acquire! [{:keys [c a] :as w} record]
  (env/acquire! c a record (keyed-request w)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-revocation-before-claim-denies-late-acquire
  (fs/with-temp-dir [path {}]
    (let [{:keys [a provider] :as w} (stored-world path)
          record (registered! w)
          id (:grant/id record)]
      (with-redefs [support/preflight-failures (partial revoke-before-claim! a id support/preflight-failures)]
        (is (= :anomalies.agent-environment/grant-inactive (anomaly/subtype (acquire! w record)))))
      (is (empty? (fake/live-namespaces provider))))))

(deftest ^{:stratum 2} test-in-flight-provision-is-not-reported-as-stopped
  (fs/with-temp-dir [path {}]
    (let [{:keys [c a provider] :as w} (stored-world path)
          record (registered! w)
          id (:grant/id record)
          result (atom nil)
          paused (partial revoke-during-provision! id result provisioning/provision)
          acquired (with-redefs [provisioning/provision paused] (acquire! w record))]
      (is (= :outcome/uncertain (:revocation/outcome @result)))
      (is (= 1 (count (:revocation/targets @result))))
      (is (= :outcome/applied (:revocation/outcome (env/revoke-provision-grant! c a id))))
      (is (fake/key-revoked? provider (:environment/namespace acquired))))))

(deftest ^{:stratum 2} test-retry-confirms-withdrawal-without-rewriting-the-fact
  (fs/with-temp-dir [path {}]
    (let [{:keys [c a now dir] :as w} (stored-world path)
          record (registered! w)
          id (:grant/id record)]
      (is (:environment/lease (acquire! w record)))
      (with-redefs [protocol/revoke-key! (constantly :outcome/uncertain)]
        (is (= :outcome/uncertain (:revocation/outcome (env/revoke-provision-grant! c a id)))))
      (is (= now (:grant/revoked-at (grant/current dir id))))
      (let [later (assoc c :controller/clock #(.plusSeconds ^Instant now 1))
            retry (env/revoke-provision-grant! later a id)]
        (is (= now (:revocation/revoked-at retry)))
        (is (= :outcome/applied (:revocation/outcome retry)))))))

(deftest ^{:stratum 2} test-publisher-stops-already-running-processes-with-no-workload-calls
  (fs/with-temp-dir [path {}]
    (let [{:keys [c a b now dir provider] :as w} (stored-world path)
          record (registered! w)
          id (:grant/id record)
          targets (mapv (fn [_] (acquire! w record)) (range 2))
          unrelated (acquire! w (registered! w))
          children (atom {})
          observed (atom [])]
      (is (every? :environment/lease (conj targets unrelated)))
      (try
        (doseq [target (into #{} (map process/address) (conj targets unrelated))]
          (swap! children assoc target (process/workload)))
        (is (= :anomalies.agent-environment/grant-wrong-principal
               (anomaly/subtype (env/revoke-provision-grant! c b id))))
        (is (nil? (:grant/revoked-at (grant/current dir id))))
        (with-redefs [protocol/cancel! (partial process/stop! dir id @children protocol/cancel! observed)]
          (let [result (env/revoke-provision-grant! c a id)]
            (is (= now (:revocation/revoked-at result)))
            (is (= :outcome/applied (:revocation/outcome result)))
            (is (= 2 (count (:revocation/targets result))))))
        (is (= (set (map (fn [target] [(:environment/uid target) now true]) targets)) (set @observed)))
        (doseq [{:environment/keys [namespace uid]} targets]
          (is (process/exited? (get @children [namespace uid])))
          (is (fake/key-revoked? provider namespace)))
        (is (.isAlive ^Process (get @children (process/address unrelated))))
        (is (false? (fake/key-revoked? provider (:environment/namespace unrelated))))
        (finally
          (run! process/retire! (vals @children)))))))

(comment (clojure.test/run-tests 'ai.miniforge.agent-environment.revocation-publisher-test))
