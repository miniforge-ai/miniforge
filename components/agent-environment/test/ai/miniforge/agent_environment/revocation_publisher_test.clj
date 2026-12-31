;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.agent-environment.revocation-publisher-test
  "Trusted durable revocation against a running process, without live infrastructure."
  (:require
   [ai.miniforge.agent-environment.conformance.fixtures :as fx]
   [ai.miniforge.agent-environment.controller :as controller]
   [ai.miniforge.agent-environment.fake :as fake]
   [ai.miniforge.agent-environment.fake.world :as world]
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.agent-environment.lease :as lease]
   [ai.miniforge.agent-environment.lifecycle.provisioning :as provisioning]
   [ai.miniforge.agent-environment.lifecycle.support :as support]
   [ai.miniforge.agent-environment.revocation-process-fixture :as process]
   [ai.miniforge.agent-environment.revocation-race-fixture :as race]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.execution-grant.interface :as grant]
   [babashka.fs :as fs]
   [clojure.test :refer [deftest is]])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} registered!
  ([{:keys [a run-id] :as w}]
   (registered! w {:environment/tenant-id (:acting/tenant-id a)
                   :environment/run-id run-id
                   :environment/namespace-key? true}))
  ([{:keys [a now expires-at dir]} scope]
   (grant/register! dir (grant/issue {:principal (str (:acting/principal-id a)) :effect-class :effect/provision
                                      :scope scope :expires-at expires-at}
                                     now))))

(defn- ^{:stratum 0} stored-world
  ([path] (stored-world path {}))
  ([path opts]
   (let [capabilities (assoc world/default-capabilities :capabilities/namespace-key? true)
         provider (env/fake-provider (assoc opts :fake/capabilities capabilities))
         w (fx/world provider :isolation/shared-kernel)
         dir (str (fs/real-path path))
         c (env/create-stored-controller dir {:provider provider :clock (constantly (:now w))
                                              :ledger (env/memory-ledger) :persist! fx/memory-persister
                                              :emit! #(swap! (:receipts w) conj %)})]
     (assoc w :dir dir :provider provider :c c))))

(defn- ^{:stratum 0} retained [c current]
  (controller/entry c (lease/lease-key current)))

(defn- ^{:stratum 0} keep-release-in-flight! [c current]
  (controller/settle! c current #(assoc % :entry/state :state/releasing)))

(def ^{:stratum 0 :private true} test-artifact-path "/work/workload.log")

(defn- ^{:stratum 0} detached-success! [running? command]
  (reset! running? true)
  (world/echo command))

(defn- ^{:stratum 0} verify-late-dispatch! [c a id running? pending gate]
  (let [stop! protocol/cancel!
        stop-then-drain! (partial race/stop-then-drain! running? stop! pending gate)]
    (with-redefs [protocol/cancel! stop-then-drain!]
      (is (= :outcome/uncertain (:revocation/outcome (env/revoke-provision-grant! c a id)))))
    (is (true? @running?))
    (with-redefs [protocol/cancel! (partial race/stopping! running? stop!)]
      (is (= :outcome/applied (:revocation/outcome (env/revoke-provision-grant! c a id)))))
    (is (false? @running?))))

(defn- ^{:stratum 0} verify-export-fence! [c a id position pending gate]
  (let [expected (if (= position :before) :outcome/applied :outcome/uncertain)]
    (is (= expected (:revocation/outcome (env/revoke-provision-grant! c a id))))
    (race/resume! gate)
    (let [result (race/await! pending)]
      (if (= position :before)
        (is (= :anomalies.agent-environment/grant-inactive (anomaly/subtype result)))
        (is (vector? result))))
    (is (= :outcome/applied (:revocation/outcome (env/revoke-provision-grant! c a id))))))

(defn- ^{:stratum 0} around-admission! [gate selected admit! c operation acting current]
  (let [selected? (= operation selected)]
    (race/pause! selected? :before gate)
    (let [recorded (admit! c operation acting current)]
      (race/pause! selected? :after gate)
      recorded)))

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

(defn- ^{:stratum 1} with-paused-admission! [position operation call! verify!]
  (let [gate {:position position :entered (promise) :resume (promise)}
        intercept (partial around-admission! gate operation support/admitted!)]
    (with-redefs [support/admitted! intercept]
      (let [pending (future (call!))]
        (try
          (race/await! (:entered gate))
          (verify! pending gate)
          (finally
            (race/resume! gate)
            (future-cancel pending)))))))

(deftest ^{:stratum 1} test-observe-the-retained-lease-after-enforced-withdrawal
  (fs/with-temp-dir [path {}]
    (let [{:keys [c a run-id] :as w} (stored-world path)
          record (registered! w {:environment/tenant-id (:acting/tenant-id a) :environment/run-id run-id})
          id (:grant/id record)
          request (fx/request w a)
          lease (:environment/lease (env/acquire! c a record request))
          lookup #(env/observe-initial-acquisition c a id request)]
      (is (some? lease))
      (is (= :outcome/applied (:revocation/outcome (env/revoke-provision-grant! c a id))))
      (is (= :state/cancelled (:entry/state (retained c lease))))
      (is (nil? (:environment/lease (env/initial-acquisition c a id request))))
      (is (= lease (:environment/lease (lookup))))
      (is (nil? (env/observe-initial-acquisition c a (random-uuid) request)))
      (is (= :outcome/applied (:call/outcome (env/release! c a lease))))
      (is (nil? (lookup))))))

(deftest ^{:stratum 1} test-revocation-supports-provision-grants-without-a-run-binding
  (fs/with-temp-dir [path {}]
    (let [{:keys [c a] :as w} (stored-world path)]
      (doseq [scope [{} {:environment/tenant-id (:acting/tenant-id a)}]]
        (let [record (registered! w scope)
              current (:environment/lease (env/acquire! c a record (fx/request w a)))
              result (env/revoke-provision-grant! c a (:grant/id record))]
          (is (some? current))
          (is (= :outcome/applied (:revocation/outcome result)))
          (is (= :state/cancelled (:entry/state (retained c current)))))))))

(deftest ^{:stratum 1} test-unbounded-grant-revocation-does-not-stop-or-disclose-a-foreign-lease
  (fs/with-temp-dir [path {}]
    (let [{:keys [c a b] :as w} (stored-world path)
          other (assoc b :acting/principal-id (:acting/principal-id a))
          record (registered! w {})
          current (:environment/lease (env/acquire! c a record (fx/request w a)))
          foreign (:environment/lease (env/acquire! c other record (fx/request w other)))
          result (env/revoke-provision-grant! c a (:grant/id record))]
      (is (= :outcome/uncertain (:revocation/outcome result)))
      (is (= [(lease/lease-key current)] (mapv :revocation/target (:revocation/targets result))))
      (is (= :state/provisioned (:entry/state (retained c foreign))))
      (env/revoke-provision-grant! c other (:grant/id record))
      (is (= :state/cancelled (:entry/state (retained c foreign)))))))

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

(deftest ^{:stratum 2} test-revocation-stops-a-retained-keyed-environment-without-losing-its-cleanup
  (doseq [state [:state/cleanup-uncertain :state/releasing]]
    (fs/with-temp-dir [path {}]
      (let [{:keys [c a provider] :as w} (stored-world path {:fake/uncertain-deletes? true})
            record (registered! w)
            {:environment/keys [lease namespace]} (acquire! w record)]
        (is (not= :outcome/applied (:call/outcome (env/release! c a lease))))
        (is (= :state/cleanup-uncertain (:entry/state (retained c lease))))
        (when (= :state/releasing state) (keep-release-in-flight! c lease))
        (let [cleanup (:entry/cleanup (retained c lease))]
          (is (some? cleanup))
          (is (false? (fake/key-revoked? provider namespace)))
          (is (= :outcome/applied (:revocation/outcome (env/revoke-provision-grant! c a (:grant/id record)))))
          (is (fake/key-revoked? provider namespace))
          (is (= #{:step/workload-stopped :step/namespace-key-withdrawn}
                 (into #{} (map :step/name) (:receipt/steps (last @(:receipts w))))))
          (is (= [state cleanup] ((juxt :entry/state :entry/cleanup) (retained c lease)))))))))

(deftest ^{:stratum 2} test-dispatch-after-first-stop-requires-a-fresh-stop
  (fs/with-temp-dir [path {}]
    (let [running? (atom false)
          {:keys [c a] :as w} (stored-world path {:fake/exec-fn (partial detached-success! running?)})
          record (registered! w)
          current (:environment/lease (acquire! w record))]
      (with-paused-admission! :after :environment/exec
        (partial env/exec! c a current fx/probe-command)
        (partial verify-late-dispatch! c a (:grant/id record) running?)))))

(deftest ^{:stratum 2} test-revocation-fences-exports-and-counts-existing-export-admissions
  (doseq [position [:before :after]]
    (fs/with-temp-dir [path {}]
      (let [{:keys [c a] :as w} (stored-world path)
            record (registered! w)
            current (:environment/lease (acquire! w record))
            export! (partial env/persist-artifacts! c a current [test-artifact-path])]
        (env/write-file! c a current test-artifact-path "workload log")
        (env/cancel! c a current)
        (is (vector? (export!)))
        (with-paused-admission! position :environment/persist-artifacts export!
          (partial verify-export-fence! c a (:grant/id record) position))))))

(comment (clojure.test/run-tests 'ai.miniforge.agent-environment.revocation-publisher-test))
