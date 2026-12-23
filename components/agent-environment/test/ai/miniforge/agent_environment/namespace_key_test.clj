;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.agent-environment.namespace-key-test
  "A namespace key through the controller: asked for in the request, allowed
   by the provision grant's scope, offered by the provider."
  (:require
   [ai.miniforge.agent-environment-readiness.interface :as readiness]
   [ai.miniforge.agent-environment.conformance.fixtures :as fx]
   [ai.miniforge.agent-environment.fake :as fake]
   [ai.miniforge.agent-environment.fake.world :as world]
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.agent-environment.ledger :as ledger]
   [ai.miniforge.agent-environment.ledger-faults :as faults]
   [ai.miniforge.agent-environment.lifecycle.revocation :as revocation]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.execution-grant.interface :as grant]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.nio.channels ClosedByInterruptException FileLockInterruptionException]
   [java.nio.file Files OpenOption]
   [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} offering
  "The fake's capabilities with namespace keys offered."
  (assoc world/default-capabilities :capabilities/namespace-key? true))

(defn- ^{:stratum 0} world
  "A world whose fake provider declares `capabilities`."
  [capabilities]
  (fx/world (env/fake-provider {:fake/capabilities capabilities}) :isolation/shared-kernel))

(defn- ^{:stratum 0} keyed [w] (assoc (fx/request w (:a w)) :environment/namespace-key? true))

(defn- ^{:stratum 0} key-grant
  "Issue tenant a of `w` a provision grant for its run whose scope binds the
   namespace key, and record it in `w`'s grant authority."
  [w]
  (let [acting (:a w)
        scope {:environment/tenant-id (:acting/tenant-id acting) :environment/run-id (:run-id w) :environment/namespace-key? true}
        issued (grant/issue {:principal (str (:acting/principal-id acting)) :effect-class :effect/provision
                             :scope scope :expires-at (:expires-at w)}
                            (:now w))]
    (swap! (:grants w) assoc (:grant/id issued) issued)
    issued))

(defn- ^{:stratum 0} live [w] (fake/live-namespaces (:controller/provider (:c w))))

(defn- ^{:stratum 0} reason [result] (anomaly/subtype result))

(defn- ^{:stratum 0} observe-stop! [stop! during-stop! observed provider target]
  (reset! observed (during-stop!))
  (stop! provider target))

(defn- ^{:stratum 0} withdrawal [world]
  ((juxt :receipt/outcome :receipt/steps) (last @(:receipts world))))

(def ^{:stratum 0} confirmed
  [:outcome/refused [{:step/name :step/namespace-key-withdrawn :step/outcome :outcome/applied}]])

(defn- ^{:stratum 0} pending-check []
  {:declaration/contract readiness/contract-version
   :declaration/timeout-seconds 60
   :declaration/checks [{:check/name :api :check/kind :check/command :check/timeout-seconds 1
                         :check/argv ["false"] :check/expect-exit-code 0}]})

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-keyed-request-under-a-grant-that-binds-the-key-is-acquired-and-worked-in
  (let [w (world offering)
        acquired (env/acquire! (:c w) (:a w) (key-grant w) (keyed w))
        lease (:environment/lease acquired)]
    (testing "given a provider offering keys and a grant binding the key → acquired, the key in the admitted request"
      (is (true? (get-in acquired [:environment/request :environment/namespace-key?]))))
    (testing "given that environment → exec passes the grant's recheck"
      (is (= 0 (:exec/exit (env/exec! (:c w) (:a w) lease fx/probe-command)))))
    (is (= :outcome/applied (:call/outcome (env/release! (:c w) (:a w) lease))))))

(deftest ^{:stratum 1} test-a-keyed-request-under-a-grant-without-the-binding-provisions-nothing
  (let [w (world offering)
        refused (env/acquire! (:c w) (:a w) (fx/provision-grant w (:a w)) (keyed w))]
    (testing "given a grant whose scope does not bind the key → refused, nothing provisioned"
      (is (= :anomalies.agent-environment/namespace-key-ungranted (reason refused)))
      (is (= [:outcome/refused] (fx/outcomes w :environment/acquire)))
      (is (empty? (live w))))))

(deftest ^{:stratum 1} test-a-grant-that-binds-the-key-admits-no-request-without-it
  (let [w (world offering)
        refused (env/acquire! (:c w) (:a w) (key-grant w) (fx/request w (:a w)))]
    (testing "given a request that does not ask for the key → scope mismatch, nothing provisioned"
      (is (= :anomalies.agent-environment/grant-scope-mismatch (reason refused)))
      (is (empty? (live w))))))

(deftest ^{:stratum 1} test-a-keyed-request-fails-preflight-on-a-provider-without-keys
  (let [w (world world/default-capabilities)]
    (testing "given advertised keys without a withdrawal implementation → unavailable before probe"
      (let [calls (atom {})
            provider (faults/counting (env/fake-provider {:fake/capabilities offering}) calls {})
            c (assoc (:c w) :controller/provider provider)]
        (is (= [:anomalies.agent-environment/namespace-key-unavailable]
               (:preflight/failures (env/preflight c (:a w) (keyed w)))))
        (is (empty? @calls))))
    (testing "given a provider that does not declare keys → preflight names namespace-key-unavailable"
      (is (= [:anomalies.agent-environment/namespace-key-unavailable]
             (:preflight/failures (env/preflight (:c w) (:a w) (keyed w))))))
    (testing "given an acquire → refused as preflight-failed, nothing provisioned"
      (is (= :anomalies.agent-environment/preflight-failed (reason (env/acquire! (:c w) (:a w) (key-grant w) (keyed w)))))
      (is (empty? (live w))))))

(deftest ^{:stratum 1} test-acquire-is-decided-by-the-authoritys-record-not-the-copy-presented
  (let [w (world offering)
        plain (fx/provision-grant w (:a w))
        another-run (assoc (fx/request w (:a w)) :environment/run-id (random-uuid))
        refused #(reason (env/acquire! (:c w) (:a w) %1 %2))]
    (testing "given a copy covering every run, the record only its own → scope mismatch for an unkeyed request"
      (is (= :anomalies.agent-environment/grant-scope-mismatch
             (refused (update plain :grant/scope dissoc :environment/run-id) another-run))))
    (testing "given a copy binding the key, the record without it → namespace-key-ungranted"
      (is (= :anomalies.agent-environment/namespace-key-ungranted
             (refused (assoc-in plain [:grant/scope :environment/namespace-key?] true) (keyed w)))))
    (testing "given a live copy of a revoked record → grant-inactive"
      (swap! (:grants w) update (:grant/id plain) grant/revoke :revocation/operator)
      (is (= :anomalies.agent-environment/grant-inactive (refused plain (fx/request w (:a w))))))
    (testing "given a copy naming the caller of a record issued to a colleague → grant-wrong-principal"
      (let [colleague (assoc (:a w) :acting/principal-id (random-uuid))
            theirs (fx/provision-grant w colleague)]
        (is (= :anomalies.agent-environment/grant-wrong-principal
               (refused (assoc theirs :grant/principal (str (:acting/principal-id (:a w)))) (fx/request w (:a w)))))))
    (testing "given the authority unreadable → grant-unavailable; given no record → grant-absent; each receipted"
      (let [fresh (fx/provision-grant w (:a w))]
        (swap! (:grants w) assoc (:grant/id fresh) (anomaly/anomaly :unavailable "authority down" {}))
        (is (= :anomalies.agent-environment/grant-unavailable (refused fresh (fx/request w (:a w)))))
        (swap! (:grants w) dissoc (:grant/id fresh))
        (is (= :anomalies.agent-environment/grant-absent (refused fresh (fx/request w (:a w)))))))
    (is (= (repeat 6 :outcome/refused) (fx/outcomes w :environment/acquire)))
    (is (empty? (live w)))))

(deftest ^{:stratum 1} test-acquire-judges-the-record-after-reading-it
  (let [probes (atom 0)
        w (fx/world (env/fake-provider {:fake/capabilities offering :fake/probe-fn (fn [_] (swap! probes inc))})
                    :isolation/shared-kernel)
        later (.plusSeconds ^java.time.Instant (:now w) 120)
        clock (atom (:now w))
        record (grant/issue {:principal (str (:acting/principal-id (:a w))) :effect-class :effect/provision
                             :scope {:environment/tenant-id (:acting/tenant-id (:a w)) :environment/run-id (:run-id w)}
                             :expires-at (.plusSeconds ^java.time.Instant (:now w) 60)}
                            (:now w))
        slow (assoc (:c w)
                    :controller/clock #(deref clock)
                    :controller/current-grant (fn [id] (reset! clock later) (get {(:grant/id record) record} id)))]
    (testing "given a grant that expires while the authority answers → grant-inactive, nothing provisioned"
      (is (= :anomalies.agent-environment/grant-inactive
             (reason (env/acquire! slow (:a w) record (fx/request w (:a w))))))
      (is (empty? (live w))))
    (testing "given a request that expires while the authority answers → request-expired, nothing provisioned"
      (let [plain (fx/provision-grant w (:a w))
            authority (get-in w [:c :controller/current-grant])
            slow (assoc slow :controller/current-grant (fn [id] (reset! clock later) (authority id)))
            soon (assoc (fx/request w (:a w)) :environment/expires-at (.plusSeconds ^java.time.Instant (:now w) 60))]
        (reset! clock (:now w))
        (is (= :anomalies.agent-environment/request-expired (reason (env/acquire! slow (:a w) plain soon))))
        (is (= 120 (.getSeconds (java.time.Duration/between (:now w) @clock))) "the lookup moved the clock")
        (is (= 0 @probes) "refused before the provider was probed")
        (is (empty? (live w)))
        (is (= [] (ledger/all-entries (get-in w [:c :controller/ledger]))) "nothing claimed")))))

(deftest ^{:stratum 1} test-acquire-refuses-a-request-that-expires-during-the-probe
  (let [clock (atom nil)
        w (fx/world (env/fake-provider {:fake/probe-fn (fn [_] (swap! clock #(.plusSeconds ^java.time.Instant % 120)))})
                    :isolation/shared-kernel)
        c (assoc (:c w) :controller/clock #(deref clock))
        soon (assoc (fx/request w (:a w)) :environment/expires-at (.plusSeconds ^java.time.Instant (:now w) 60))]
    (reset! clock (:now w))
    (testing "given a request that expires while the provider probes → request-expired, nothing claimed or provisioned"
      (is (= :anomalies.agent-environment/request-expired (reason (env/acquire! c (:a w) (fx/provision-grant w (:a w)) soon))))
      (is (= 120 (.getSeconds (java.time.Duration/between (:now w) @clock))) "the probe moved the clock")
      (is (empty? (live w)))
      (is (= [] (ledger/all-entries (get-in w [:c :controller/ledger]))) "nothing claimed"))))

(deftest ^{:stratum 1} test-an-expired-replay-cannot-return-an-existing-environment
  (let [clock (atom nil)
        advance? (atom false)
        probe (fn [_] (when @advance? (swap! clock #(.plusSeconds ^java.time.Instant % 120))))
        w (fx/world (env/fake-provider {:fake/probe-fn probe}) :isolation/shared-kernel)
        c (assoc (:c w) :controller/clock #(deref clock))
        grant (fx/provision-grant w (:a w))
        request (assoc (fx/request w (:a w)) :environment/expires-at (.plusSeconds ^java.time.Instant (:now w) 60))]
    (reset! clock (:now w))
    (is (map? (:environment/lease (env/acquire! c (:a w) grant request))))
    (reset! advance? true)
    (is (= :anomalies.agent-environment/request-expired (reason (env/acquire! c (:a w) grant request))))
    (is (= 1 (count (live w))))))

(deftest ^{:stratum 1} test-a-throwing-authority-refuses-the-acquire
  (let [w (world offering)
        grant (key-grant w)
        request (keyed w)
        acquire (fn [t]
                  (let [c (assoc (:c w) :controller/current-grant (fn [_] (throw t)))]
                    (env/acquire! c (:a w) grant request)))]
    (is (= :anomalies.agent-environment/grant-unavailable
           (reason (acquire (ex-info "authority unavailable" {})))))
    (is (= :anomalies.agent-environment/grant-unavailable
           (reason (acquire (java.net.SocketTimeoutException. "read timed out"))))
        "a timeout, though an InterruptedIOException, is a refusal")
    (is (not (Thread/interrupted)))
    (is (= [:outcome/refused :outcome/refused] (fx/outcomes w :environment/acquire)))
    (is (empty? (ledger/all-entries (get-in w [:c :controller/ledger]))))
    (is (empty? (live w)))
    (is (thrown? AssertionError (acquire (AssertionError. "fatal"))))
    (doseq [exception [(InterruptedException.) (ClosedByInterruptException.) (FileLockInterruptionException.)
                       (java.io.InterruptedIOException.) (proxy [ClosedByInterruptException] [])
                       (proxy [FileLockInterruptionException] [])]]
      (let [interrupted (try
                          (acquire exception)
                          (catch Exception raised [(identical? exception raised) (Thread/interrupted)]))]
        (is (= [true true] interrupted) (str (class exception)))))))

(deftest ^{:stratum 1} test-a-keyed-environment-is-refused-work-once-its-grant-no-longer-binds-the-key
  (let [w (world offering)
        granted (key-grant w)
        lease (:environment/lease (env/acquire! (:c w) (:a w) granted (keyed w)))]
    (swap! (:grants w) update (:grant/id granted) update :grant/scope dissoc :environment/namespace-key?)
    (testing "given the authority's record without the binding → exec refused as namespace-key-ungranted"
      (is (= :anomalies.agent-environment/namespace-key-ungranted (reason (env/exec! (:c w) (:a w) lease fx/probe-command)))))
    (is (fake/key-revoked? (:controller/provider (:c w)) (first (live w))))
    (is (= :outcome/applied (:call/outcome (env/release! (:c w) (:a w) lease))))))

(deftest ^{:stratum 1} test-an-authority-outage-preserves-the-key-but-refuses-work
  (let [w (world offering)
        {:keys [c a]} w
        provider (:controller/provider c)
        granted (key-grant w)
        acquired (env/acquire! c a granted (keyed w))
        lease (:environment/lease acquired)
        room (:environment/namespace acquired)]
    (testing "given a keyed lease and an unavailable authority → no exec or withdrawal, release still works"
      (swap! (:grants w) assoc (:grant/id granted) (anomaly/anomaly :unavailable "authority down" {}))
      (is (= :anomalies.agent-environment/grant-unavailable (reason (env/exec! c a lease fx/probe-command))))
      (is (false? (fake/key-revoked? provider room)))
      (is (empty? (fake/commands provider room)))
      (is (= :outcome/applied (:call/outcome (env/release! c a lease)))))))

(defn- ^{:stratum 1} revoked-world [key?]
  (let [w (world offering)
        grant (if key? (key-grant w) (fx/provision-grant w (:a w)))
        request (if key? (keyed w) (fx/request w (:a w)))
        acquired (env/acquire! (:c w) (:a w) grant request)]
    (swap! (:grants w) update (:grant/id grant) grant/revoke :revocation/operator)
    (assoc w :provider (:controller/provider (:c w))
           :grant-id (:grant/id grant)
           :room (:environment/namespace acquired) :lease (:environment/lease acquired))))

(deftest ^{:stratum 1} test-judge-withdraws-the-key-on-its-next-grant-check
  (let [fail-check (constantly {:exec/exit 1 :exec/stdout "" :exec/stderr ""})
        provider (env/fake-provider {:fake/capabilities offering :fake/exec-fn fail-check})
        w (fx/world provider :isolation/shared-kernel)
        grant (key-grant w)
        revoke (fn [_] (swap! (:grants w) update (:grant/id grant) grant/revoke :revocation/operator) true)
        c (assoc (:c w) :controller/sleep! revoke)
        acquired (env/acquire! c (:a w) grant (keyed w))
        room (:environment/namespace acquired)
        lease (:environment/lease acquired)]
    (testing "given revocation between attempts → no second check and the binding withdrawn"
      (is (= :anomalies.agent-environment/grant-inactive (reason (env/judge! c (:a w) lease (pending-check) nil))))
      (is (= confirmed (withdrawal w)))
      (is (= 1 (count (fake/checks provider room))))
      (is (fake/key-revoked? provider room)))
    (is (= :outcome/applied (:call/outcome (env/release! c (:a w) lease))))))

(deftest ^{:stratum 1} test-a-withdrawn-keys-receipt-says-the-ledger-did-not-record-the-calls-end
  (testing "given a revocation between a judge's attempts, and a ledger down from then on → refused, with both steps"
    (let [faults (atom {:reads? true})
          fail-check (constantly {:exec/exit 1 :exec/stdout "" :exec/stderr ""})
          provider (env/fake-provider {:fake/capabilities offering :fake/exec-fn fail-check})
          w (fx/world provider :isolation/shared-kernel (faults/flaky (env/memory-ledger) faults))
          grant (key-grant w)
          revoke (fn [_]
                   (swap! (:grants w) update (:grant/id grant) grant/revoke :revocation/operator)
                   (swap! faults assoc :writes 0)
                   true)
          lease (:environment/lease (env/acquire! (:c w) (:a w) grant (keyed w)))]
      (is (= :anomalies.agent-environment/grant-inactive
             (reason (env/judge! (assoc (:c w) :controller/sleep! revoke) (:a w) lease (pending-check) nil))))
      (is (= (update confirmed 1 conj {:step/name :step/call-end-recorded :step/outcome :outcome/uncertain})
             (withdrawal w))))))

(deftest ^{:stratum 1} test-proactive-enforcement-requires-the-exact-confirmed-revocation
  (let [{:keys [c a grants] :as w} (world offering)
        provider (:controller/provider c)
        granted (key-grant w)
        id (:grant/id granted)
        {:environment/keys [namespace lease]} (env/acquire! c a granted (keyed w))]
    (is (= :anomalies.agent-environment/grant-not-revoked
           (reason (revocation/enforce! c a id lease))))
    (swap! grants update id grant/revoke :revocation/operator)
    (is (= :anomalies.agent-environment/stale-lease
           (reason (revocation/enforce! c a id (update lease :lease/generation inc)))))
    (swap! grants dissoc id)
    (is (= :anomalies.agent-environment/grant-absent
           (reason (revocation/enforce! c a id lease))))
    (is (false? (fake/key-revoked? provider namespace)))
    (is (= :outcome/applied (:call/outcome (env/release! c a lease))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-revocation-withdraws-only-the-authorized-leases-key
  (doseq [key? [true false]]
    (let [{:keys [c a b lease provider room] :as w} (revoked-world key?)]
      (testing "given a foreign caller → no withdrawal on the caller's behalf"
        (is (= :anomalies.agent-environment/forged-tenant (reason (env/exec! c b lease fx/probe-command))))
        (is (false? (fake/key-revoked? provider room))))
      (testing "given an inactive grant twice → both calls refused, only a keyed lease loses its binding"
        (dotimes [_ 2]
          (is (= :anomalies.agent-environment/grant-inactive (reason (env/exec! c a lease fx/probe-command))))
          (is (= (if key? confirmed [:outcome/refused []]) (withdrawal w)))
          (is (= key? (fake/key-revoked? provider room))))
        (is (empty? (fake/commands provider room)))
        (is (= :outcome/applied (:call/outcome (env/release! c a lease))))))))

(deftest ^{:stratum 2} test-confirmed-revocation-stops-work-without-a-later-workload-call
  (doseq [key? [true false]]
    (let [{:keys [c a b grant-id lease provider room] :as w} (revoked-world key?)]
      (is (= :anomalies.agent-environment/forged-tenant
             (reason (revocation/enforce! c b grant-id lease))))
      (is (false? (fake/key-revoked? provider room)))
      (dotimes [_ 2]
        (is (= :outcome/applied (:call/outcome (revocation/enforce! c a grant-id lease)))))
      (let [receipt (last @(:receipts w))]
        (is (= :environment/cancel (:receipt/operation receipt)))
        (is (= :revocation/operator (:receipt/reason receipt)))
        (is (= (cond-> #{:step/workload-stopped} key? (conj :step/namespace-key-withdrawn))
               (into #{} (map :step/name) (:receipt/steps receipt)))))
      (is (= key? (fake/key-revoked? provider room)))
      (is (empty? (fake/commands provider room)))
      (is (= :anomalies.agent-environment/environment-cancelled
             (reason (env/exec! c a lease fx/probe-command))))
      (is (= :outcome/applied (:call/outcome (env/release! c a lease)))))))

(deftest ^{:stratum 2} test-revocation-fences-the-lease-before-provider-stop
  (let [{:keys [c a grant-id lease provider room]} (revoked-world true)
        observed (atom nil)
        exec! (partial env/exec! c a lease fx/probe-command)
        stop! (partial observe-stop! protocol/cancel! exec! observed)]
    (with-redefs [protocol/cancel! stop!]
      (is (= :outcome/applied (:call/outcome (revocation/enforce! c a grant-id lease)))))
    (is (= :anomalies.agent-environment/environment-cancelled (reason @observed)))
    (is (empty? (fake/commands provider room)))))

(deftest ^{:stratum 2} test-unconfirmed-withdrawal-does-not-skip-stop-or-claim-success
  (let [{:keys [c a grant-id lease provider room] :as w} (revoked-world true)]
    (with-redefs [protocol/revoke-key! (constantly :outcome/uncertain)]
      (is (= :outcome/uncertain (:call/outcome (revocation/enforce! c a grant-id lease)))))
    (let [[outcome steps] (withdrawal w)]
      (is (= :outcome/uncertain outcome))
      (is (= {:step/namespace-key-withdrawn :outcome/uncertain :step/workload-stopped :outcome/applied}
             (into {} (map (juxt :step/name :step/outcome)) steps))))
    (is (false? (fake/key-revoked? provider room)))
    (is (= :outcome/applied (:call/outcome (revocation/enforce! c a grant-id lease))))
    (is (fake/key-revoked? provider room))))

(deftest ^{:stratum 2} test-an-interrupted-withdrawal-still-records-the-refusal
  (let [{:keys [c a lease provider]} (revoked-world true)
        caller (Thread/currentThread)
        interrupting (reify protocol/NamespaceKeyProvider
                       (revoke-key! [_ target]
                         (.interrupt caller)
                         (protocol/revoke-key! provider target)))
        path (Files/createTempFile "key-receipt-" ".edn" (make-array FileAttribute 0))
        emit (fn [receipt]
               (let [fields ((juxt :receipt/outcome :receipt/steps) receipt)]
                 (Files/writeString path (pr-str fields) (make-array OpenOption 0))))
        controller (assoc c :controller/provider interrupting :controller/emit! emit)]
    (try
      (testing "given interruption during withdrawal → durable refusal and restored interrupt"
        (let [result (env/exec! controller a lease fx/probe-command)
              interrupted? (Thread/interrupted)]
          (is interrupted?)
          (is (= :anomalies.agent-environment/grant-inactive (reason result)))
          (is (= (pr-str confirmed) (Files/readString path)))))
      (finally
        (Thread/interrupted)
        (Files/deleteIfExists path)
        (env/release! c a lease)))))

(deftest ^{:stratum 2} test-revocation-does-not-touch-a-recreated-namespace
  (let [{:keys [c a lease provider room]} (revoked-world true)]
    (testing "given withdrawal before name reuse → a fresh UID inherits no withdrawal"
      (is (= :anomalies.agent-environment/grant-inactive (reason (env/exec! c a lease fx/probe-command))))
      (is (fake/key-revoked? provider room))
      (fake/replace-uid! provider room)
      (is (false? (fake/key-revoked? provider room)))))
  (let [{:keys [c a lease provider room] :as w} (revoked-world true)]
    (fake/replace-uid! provider room)
    (testing "given another UID under the same name → no confirmation and no change to the replacement"
      (is (= :anomalies.agent-environment/key-revocation-uncertain (reason (env/exec! c a lease fx/probe-command))))
      (is (= (assoc-in confirmed [1 0 :step/outcome] :outcome/uncertain) (withdrawal w)))
      (is (false? (fake/key-revoked? provider room))))))
