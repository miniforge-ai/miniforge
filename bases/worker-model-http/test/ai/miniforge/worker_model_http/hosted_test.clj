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
(ns ai.miniforge.worker-model-http.hosted-test
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.interface.protocol :as environment-protocol]
   [ai.miniforge.agent-worker.interface :as worker]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.interface :as effect]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.file-durability.interface :as durability]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.worker-model-http.handler-test :as fixture]
   [ai.miniforge.worker-model-http.interface :as gateway]
   [ai.miniforge.worker-model.interface :as model]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is]])
  (:import [java.nio.file Files]
           [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} profile fixture/profile)

(defn- ^{:stratum 0} issue [acting class scope ^Instant now & [ttl-seconds]]
  (grant/issue {:principal (str (:acting/principal-id acting)) :effect-class class
                :scope scope :constraints {:constraint/max-count 1}
                :expires-at (.plusSeconds now (or ttl-seconds 180))}
               now))

(defn- ^{:stratum 0} effect-dir [directory]
  (str (io/file directory "grants" "model-effects")))

(defn- ^{:stratum 0} control-dir [directory]
  (str (io/file directory "grants" "model-controls")))

(defn- ^{:stratum 0} publish-controls! [{:keys [controls authority]} tenant f]
  (let [k (model/hosted-policy-key tenant)
        {:ledger/keys [revision entry]} (store/read-entry controls k)]
    (is (pos-int? (:ledger/revision ((:write-controls! authority) tenant revision (f entry)))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} runtime [directory]
  (let [now (atom (Instant/parse "2026-12-15T12:00:00Z"))
        observe-model! (atom (fn [seen _] seen))
        provider (env/fake-provider {:fake/model-observe! #(@observe-model! %1 %2)})
        pin (select-keys (grant/open-admission-store! directory) [:store/id :store/backend :store/lock-domain])
        receipts (atom [])
        leases (env/memory-ledger)
        on-lease-read! (atom (fn [_] nil))
        on-lease-write! (atom (fn [_] nil))
        observed-leases (reify store/LedgerStore
                          (read-entry [_ k]
                            (let [result (store/read-entry leases k)]
                              (@on-lease-read! (:ledger/entry result))
                              result))
                          (write-entry! [_ k revision entry]
                            (@on-lease-write! entry)
                            (store/write-entry! leases k revision entry))
                          (entries [_] (store/entries leases)))
        environment (env/create-controller
                     {:provider provider :clock #(deref now)
                      :emit! #(swap! receipts conj %) :persist! (constantly nil) :ledger observed-leases
                      :model-grant-directory directory :model-authority-pin pin})
        controls (ledger/file-ledger (control-dir directory))
        policy-key? #(= :worker-model/tenant (first %))
        before-control-read! (atom (fn [_] nil))
        observed-controls (reify store/LedgerStore
                            (read-entry [_ k]
                              (when (policy-key? k) (@before-control-read! k))
                              (store/read-entry controls k))
                            (write-entry! [_ k revision entry]
                              (store/write-entry! controls k revision entry))
                            (entries [_] (store/entries controls))
                            store/ConfirmEntry
                            (confirm-entry! [_ k expected] (store/confirm-entry! controls k expected)))
        calls (atom [])
        respond! (atom (fn [_] (fixture/answer "resp_hosted")))
        options {:environment environment :credential-ttl-seconds 30
                 :grant-directory directory :clock #(deref now)
                 :generate! (fn [call] (swap! calls conj call) (@respond! call))}
        authority (with-redefs [ledger/file-ledger (fn [dir]
                                                     (is (= (control-dir directory) dir))
                                                     observed-controls)]
                    (model/hosted-authority options))]
    {:options options :now now :controls controls :pin pin :before-read! before-control-read!
     :respond! respond! :provider provider :receipts receipts
     :calls calls :on-lease-read! on-lease-read! :on-lease-write! on-lease-write!
     :observe-model! observe-model! :authority authority}))

(defn- ^{:stratum 1} workload [{:keys [options now authority] :as r} & [session-ttl]]
  (let [{:keys [environment grant-directory]} options
        tenant (random-uuid) run (random-uuid) task (random-uuid)
        acting {:acting/tenant-id tenant :acting/principal-id (random-uuid) :acting/established-at (str @now)}
        provision (issue acting :effect/provision {:environment/tenant-id tenant :environment/run-id run} @now)
        spend (issue acting :effect/spend {:worker/tenant-id tenant :worker/run-id run :worker/task-id task} @now session-ttl)
        digest (apply str (repeat 64 "a"))
        config {:config/worker :worker/codex :config/workdir "/fixture" :config/model (:model/id profile)}]
    (is (= (:grant/id provision) (:grant/id (grant/register! grant-directory provision))))
    (is (= (:grant/id spend) (:grant/id (grant/register! grant-directory spend))))
    (let [request {:environment/contract-version env/contract-version :environment/tenant-id tenant
                   :environment/principal-id (:acting/principal-id acting)
                   :environment/run-id run :environment/task-id task
                   :environment/template-hash digest :environment/policy-hash digest
                   :environment/isolation :isolation/shared-kernel
                   :environment/limits {:limits/cpu-millicores 500 :limits/memory-mib 512
                                        :limits/ephemeral-storage-mib 1024}
                   :environment/expires-at (.plusSeconds ^Instant @now 90)}
          acquired (env/acquire! environment acting provision request)
          lease (:environment/lease acquired)
          binding (worker/bind acting lease spend config 1)
          _ ((:record-launch! authority) binding profile)
          credential ((:issue-credential! authority) acting binding profile)]
      (publish-controls! r tenant
                         #(assoc % :policy {:policy/revision (:model/policy-revision profile)
                                            :policy/destinations {[:openai/responses (:model/id profile)] #{:fixture/public}}}))
      (is (string? (:credential/token credential)))
      {:lease lease :binding binding :acting acting :credential credential :spend spend :provision provision :request request
       :target {:target/namespace (:environment/namespace acquired) :target/uid (:lease/environment-uid lease)
                :target/generation (:lease/generation lease)}})))

(defn- ^{:stratum 1} approve!
  ([r workload body labels] (approve! r workload profile body labels))
  ([{:keys [options now] :as r} {:keys [binding acting]} selected-profile body labels]
   (let [input (gateway/normalize-request selected-profile body)
         scope (model/hosted-scope binding selected-profile input)
         grant (issue acting :effect/spend scope @now)
         approval {:context/scope scope :context/labels labels :context/grant-id (:grant/id grant)}
         envelope (effect/sign-envelope {:envelope/id (random-uuid) :envelope/decision :allow
                                         :envelope/model-approval-sha256 (model/hosted-approval-digest approval)})]
     (is (= (:grant/id grant) (:grant/id (grant/register! (:grant-directory options) grant))))
     (publish-controls! r (:acting/tenant-id acting)
                        #(assoc-in % [:approvals (:effect/id scope)] {:approval approval :envelope envelope}))
     scope)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-different-root-with-the-original-marker-cannot-use-the-authority-pin
  (fixture/with-store
    (fn [directory]
      (let [{:keys [pin]} (runtime directory)
            copy-root (str directory "/stale-copy")
            marker (io/file directory "grants" ".admission-store.edn")
            copied (io/file copy-root "grants" ".admission-store.edn")]
        (io/make-parents copied)
        (Files/createLink (.toPath copied) (.toPath marker))
        (let [generation (io/file (effect-dir directory) ".ownership-root")
              copied-generation (io/file (effect-dir copy-root) ".ownership-root")]
          (io/make-parents copied-generation)
          (Files/createLink (.toPath copied-generation) (.toPath generation)))
        (let [generation (io/file (control-dir directory) ".ownership-root")
              copied-generation (io/file (control-dir copy-root) ".ownership-root")]
          (io/make-parents copied-generation)
          (Files/createLink (.toPath copied-generation) (.toPath generation)))
        (let [opened (env/create-controller
                      {:provider (env/fake-provider {}) :clock #(Instant/now)
                       :emit! (constantly nil) :persist! (constantly nil) :ledger (env/memory-ledger)
                       :model-grant-directory copy-root :model-authority-pin pin})]
          (is (= :unavailable (:anomaly/type opened))))))))

(deftest ^{:stratum 2} test-hosted-control-plane-must-match-the-pinned-lock-domain
  (fixture/with-store
    (fn [directory]
      (let [{:keys [pin]} (runtime directory)
            settings {:provider (env/fake-provider {}) :clock #(Instant/now)
                      :emit! (constantly nil) :persist! (constantly nil) :ledger (env/memory-ledger)
                      :model-grant-directory directory}
            wrong-domain (assoc pin :store/lock-domain (random-uuid))]
        (is (= :unavailable (:anomaly/type (env/create-controller (assoc settings :model-authority-pin wrong-domain)))))
        (let [controller (env/create-controller (assoc settings :model-authority-pin pin))]
          (is (= pin (select-keys (env/model-authority-store controller) (keys pin)))))))))

(deftest ^{:stratum 2} test-hosted-workload-and-context-run-through-the-http-boundary
  (fixture/with-store
    (fn [directory]
      (let [{:keys [authority options calls] :as r} (runtime directory)
            a (workload r)
            b (workload r)
            token (get-in a [:credential :credential/token])
            body fixture/turn
            scope (approve! r a body #{:fixture/public})
            handler (gateway/hosted-handler authority profile)]
        (doseq [req [(fixture/post (get-in b [:credential :credential/token]) body)
                     (fixture/post token (assoc body "instructions" "changed context"))
                     (fixture/post (str token "X") body)]]
          (is (= 403 (:status (handler req)))))
        (is (empty? @calls))
        (is (= 200 (:status (handler (fixture/post token body)))))
        (let [record (effect/read-record (effect-dir directory) (:effect/id scope))]
          (is (= :succeeded (:effect/state record)))
          (is (= {:model/provider-id "resp_hosted"} (:effect/observed record)))
          (is (not (str/includes? (pr-str record) "fixture context"))))
        (let [reopened (model/hosted-authority options)
              retry (gateway/hosted-handler reopened profile)
              rotated ((:issue-credential! reopened) (:acting a) (:binding a) profile)]
          (is (= 409 (:status (retry (fixture/post token body)))))
          (is (= 409 (:status (retry (fixture/post (:credential/token rotated) body)))))
          (is (not (str/includes? (pr-str (store/entries (:controls r))) token))))
        (is (= 1 (count @calls)))))))

(deftest ^{:stratum 2} test-gateways-share-pinned-hosted-credentials-and-policy
  (fixture/with-store
    (fn [directory]
      (let [{:keys [authority options controls calls] :as r} (runtime directory)
            a (workload r)
            b (workload r)
            peer (model/hosted-authority options)
            handler (gateway/hosted-handler authority profile)
            tenant (get-in b [:acting :acting/tenant-id])
            alternate (ledger/file-ledger (str directory "/different-controls"))]
        (approve! r a fixture/turn #{:fixture/public})
        (let [scope (approve! r b fixture/turn #{:fixture/public})
              {:ledger/keys [revision entry]} (store/read-entry controls (model/hosted-policy-key tenant))]
          (is (nil? (model/hosted-authority (assoc options :controls alternate))))
          (is (nil? (model/hosted-authority (assoc options :credentials alternate))))
          (is (nil? (model/hosted-authority (assoc options :launches alternate))))
          (is (some? (model/hosted-authority (assoc options :readiness-wait-ms 60000))))
          (doseq [invalid [0 60001 "1000"]]
            (is (nil? (model/hosted-authority (assoc options :readiness-wait-ms invalid)))))
          (is (map? ((:revoke-credential! peer) (get-in a [:credential :credential/id]))))
          (is (map? ((:write-controls! peer) tenant revision (update entry :approvals dissoc (:effect/id scope)))))
          (is (= 403 (:status (handler (fixture/post (get-in a [:credential :credential/token]) fixture/turn)))))
          (is (= 403 (:status (handler (fixture/post (get-in b [:credential :credential/token]) fixture/turn)))))
          (is (empty? @calls)))
        (is (.renameTo (io/file (control-dir directory)) (io/file directory "original-controls")))
        (is (.mkdir (io/file (control-dir directory))))
        (is (nil? (model/hosted-authority options)))
        (is (= 503 (:status (handler (fixture/post (get-in b [:credential :credential/token]) fixture/turn)))))))))

(deftest ^{:stratum 2} test-peer-refuses-policy-when-publication-and-rollback-fail
  (doseq [failure-step [1 2]]
    (fixture/with-store
      (fn [directory]
        (let [{:keys [authority options controls calls] :as r} (runtime directory)
              {:keys [acting credential] :as workload} (workload r)
              tenant (:acting/tenant-id acting)
              _ (approve! r workload fixture/turn #{:fixture/private})
              key (model/hosted-policy-key tenant)
              {:ledger/keys [revision entry]} (store/read-entry controls key)
              path [:policy :policy/destinations [:openai/responses (:model/id profile)]]
              allowed (update-in entry path conj :fixture/private)
              peer-authority (model/hosted-authority options)
              peer (gateway/hosted-handler peer-authority profile)
              original (gateway/hosted-handler authority profile)
              request #(fixture/post (:credential/token credential) fixture/turn)
              publish! durability/publish-bytes!
              steps (atom 0)
              outage (anomaly/anomaly :fault "fixture policy publication could not be confirmed" {})]
          (is (= 403 (:status (peer (request)))))
          (with-redefs [durability/publish-bytes! (fn [tmp bytes place!]
                                                    (let [step (swap! steps inc)]
                                                      (cond
                                                        (= failure-step step) (do (publish! tmp bytes place!) outage)
                                                        (= (inc failure-step) step) outage
                                                        :else (publish! tmp bytes place!))))]
            (let [failed ((:write-controls! authority) tenant revision allowed)]
              (is (some? (get-in failed [:anomaly/data :ledger/undo])))))
          (let [raw (ledger/file-ledger (control-dir directory))
                before (store/read-entry raw key)]
            (is (= (if (= 1 failure-step) entry allowed) (:ledger/entry before)))
            (with-redefs [durability/confirm! (constantly outage)]
              (is (anomaly/anomaly? ((:write-controls! peer-authority) tenant revision allowed))))
            (is (= before (store/read-entry raw key))))
          (is (= 503 (:status (peer (request)))))
          (is (= 503 (:status (original (request)))))
          (is (empty? @calls))
          (is (= :unavailable (:anomaly/type ((:write-controls! peer-authority) tenant revision entry))))
          (is (= {:ledger/revision (inc revision)} ((:write-controls! peer-authority) tenant revision allowed)))
          (let [reopened (ledger/file-ledger (control-dir directory))]
            (is (= (inc revision) (:ledger/revision (store/read-entry reopened key)))))
          (is (= 200 (:status (peer (request)))))
          (is (= 409 (:status (original (request)))))
          (is (= 1 (count @calls))))))))

(deftest ^{:stratum 2} test-restored-policy-must-match-its-publication-receipt
  (fixture/with-store
    (fn [directory]
      (let [{:keys [authority controls options calls] :as r} (runtime directory)
            {:keys [acting credential] :as workload} (workload r)
            tenant (:acting/tenant-id acting)
            scope (approve! r workload fixture/turn #{:fixture/public})
            key (model/hosted-policy-key tenant)
            {:ledger/keys [revision entry]} (store/read-entry controls key)
            peer (gateway/hosted-handler (model/hosted-authority options) profile)
            request #(fixture/post (:credential/token credential) fixture/turn)
            withdrawn (update entry :approvals dissoc (:effect/id scope))]
        (is (= (inc revision) (:ledger/revision ((:write-controls! authority) tenant revision withdrawn))))
        (is (= 403 (:status (peer (request)))))
        (is (= (+ revision 2) (:ledger/revision (store/write-entry! controls key (inc revision) entry))))
        (is (= 503 (:status (peer (request)))))
        (is (empty? @calls))))))

(deftest ^{:stratum 2} test-invalid-expected-revision-cannot-publish-a-policy-fence
  (fixture/with-store
    (fn [directory]
      (let [{:keys [authority options controls calls] :as r} (runtime directory)
            {:keys [acting credential] :as workload} (workload r)
            scope (approve! r workload fixture/turn #{:fixture/public})
            tenant (:acting/tenant-id acting)
            key (model/hosted-policy-key tenant)
            {:ledger/keys [revision entry]} (store/read-entry controls key)
            withdrawn (update entry :approvals dissoc (:effect/id scope))
            peer (model/hosted-authority options)
            handler (gateway/hosted-handler peer profile)
            before (store/entries controls)
            writes (atom 0)
            publish! durability/publish-bytes!]
        (with-redefs [durability/publish-bytes! (fn [& args] (swap! writes inc) (apply publish! args))]
          (is (= :conflict (:anomaly/type ((:write-controls! authority) tenant (inc revision) withdrawn)))))
        (is (zero? @writes))
        (is (= before (store/entries controls)))
        (is (= {:ledger/revision (inc revision)} ((:write-controls! peer) tenant revision withdrawn)))
        (is (= 403 (:status (handler (fixture/post (:credential/token credential) fixture/turn)))))
        (is (empty? @calls))))))

(deftest ^{:stratum 2} test-exact-policy-retry-confirms-an-uncertain-completion
  (fixture/with-store
    (fn [directory]
      (let [{:keys [authority options controls calls] :as r} (runtime directory)
            {:keys [acting credential] :as workload} (workload r)
            tenant (:acting/tenant-id acting)
            _ (approve! r workload fixture/turn #{:fixture/private})
            key (model/hosted-policy-key tenant)
            {:ledger/keys [revision entry]} (store/read-entry controls key)
            allowed (update-in entry [:policy :policy/destinations [:openai/responses (:model/id profile)]] conj :fixture/private)
            peer (model/hosted-authority options)
            handler (gateway/hosted-handler peer profile)
            request #(fixture/post (:credential/token credential) fixture/turn)
            publish! durability/publish-bytes!
            steps (atom 0)
            outage (anomaly/anomaly :fault "fixture completion confirmation failed" {})]
        (with-redefs [durability/publish-bytes! (fn [tmp bytes place!]
                                                  (case (swap! steps inc)
                                                    3 (do (publish! tmp bytes place!) outage)
                                                    4 outage
                                                    (publish! tmp bytes place!)))]
          (let [failed ((:write-controls! authority) tenant revision allowed)]
            (is (= (inc revision) (get-in failed [:anomaly/data :publication/committed-revision])))))
        (with-redefs [durability/confirm! (constantly outage)]
          (is (= 503 (:status (handler (request)))))
          (is (anomaly/anomaly? ((:write-controls! peer) tenant revision allowed))))
        (is (= {:ledger/revision (inc revision)} ((:write-controls! peer) tenant revision allowed)))
        (is (= (inc revision) (:ledger/revision (store/read-entry controls key))))
        (is (= 200 (:status (handler (request)))))
        (is (= 1 (count @calls)))))))

(deftest ^{:stratum 2} test-an-unapproved-payload-does-not-observe-the-provider
  (fixture/with-store
    (fn [directory]
      (let [{:keys [authority observe-model! calls] :as r} (runtime directory)
            {:keys [credential] :as workload} (workload r)
            token (:credential/token credential)
            handler (gateway/hosted-handler authority profile)
            observations (atom 0)]
        (reset! observe-model! (fn [seen _] (swap! observations inc) seen))
        (is (= 403 (:status (handler (fixture/post token fixture/turn)))))
        (is (zero? @observations))
        (approve! r workload fixture/turn #{:fixture/public})
        (is (= 200 (:status (handler (fixture/post token fixture/turn)))))
        (is (pos? @observations))
        (is (= 1 (count @calls)))))))

(deftest ^{:stratum 2} test-peer-confirms-pending-credential-revocation
  (fixture/with-store
    (fn [directory]
      (let [{:keys [authority options calls] :as r} (runtime directory)
            {:keys [credential] :as workload} (workload r)
            id (:credential/id credential)
            token (:credential/token credential)
            _ (approve! r workload fixture/turn #{:fixture/public})
            publish! durability/publish-bytes!
            steps (atom 0)
            outage (anomaly/anomaly :fault "fixture credential revocation sync failed" {})]
        (with-redefs [durability/publish-bytes! (fn [tmp bytes place!]
                                                  (case (swap! steps inc)
                                                    2 (do (publish! tmp bytes place!) outage)
                                                    3 outage
                                                    (publish! tmp bytes place!)))]
          (is (some? (get-in ((:revoke-credential! authority) id) [:anomaly/data :ledger/undo]))))
        (let [peer (model/hosted-authority options)
              handler (gateway/hosted-handler peer profile)]
          (is (= 503 (:status (handler (fixture/post token fixture/turn)))))
          (is (map? ((:revoke-credential! peer) id)))
          (is (= 403 (:status (handler (fixture/post token fixture/turn)))))
          (is (empty? @calls)))))))

(deftest ^{:stratum 2} test-hosted-policy-refuses-restricted-unknown-mixed-and-stale-approvals
  (fixture/with-store
    (fn [directory]
      (let [{:keys [authority calls controls] :as r} (runtime directory)
            {:keys [credential acting] :as workload} (workload r)
            handler (gateway/hosted-handler authority profile)
            token (:credential/token credential)
            tenant (:acting/tenant-id acting)]
        (doseq [labels [#{:fixture/restricted} #{:fixture/unknown} #{:fixture/public :fixture/restricted} #{}]]
          (let [body (assoc fixture/turn "instructions" (str (random-uuid)))]
            (approve! r workload body labels)
            (is (= 403 (:status (handler (fixture/post token body)))))))
        (let [scope (approve! r workload fixture/turn #{:fixture/public})
              envelope-path [:approvals (:effect/id scope) :envelope]
              entry (:ledger/entry (store/read-entry controls (model/hosted-policy-key tenant)))]
          (publish-controls! r tenant #(assoc-in % (conj envelope-path :envelope/id) (random-uuid)))
          (is (= 403 (:status (handler (fixture/post token fixture/turn)))))
          (publish-controls! r tenant #(assoc-in % envelope-path (get-in entry envelope-path)))
          (publish-controls! r tenant #(assoc-in % [:policy :policy/revision] "fixture-r2"))
          (is (= 403 (:status (handler (fixture/post token fixture/turn))))))
        (is (empty? @calls))))))

(deftest ^{:stratum 2} test-live-revocation-cancellation-and-expiry-fence-dispatch
  (doseq [fence [:revocation :lease :expiry :launch-grant :provision-grant :invocation-grant :provider-target :policy]]
    (fixture/with-store
      (fn [directory]
        (let [{:keys [authority options calls before-read! now provider] :as r} (runtime directory)
              {:keys [credential acting lease spend provision] :as workload} (workload r)
              scope (approve! r workload fixture/turn #{:fixture/public})
              handler (gateway/hosted-handler authority profile)
              token (:credential/token credential)
              reads (atom 0)]
          (reset! before-read!
                  (fn [_]
                    (when (= 2 (swap! reads inc))
                      (case fence
                        :revocation ((:revoke-credential! authority) (:credential/id credential))
                        :lease (env/cancel! (:environment options) acting lease)
                        :expiry (swap! now #(.plusSeconds ^Instant % 30))
                        :launch-grant (grant/revoke-stored! directory (:grant/id spend) :revocation/operator @now)
                        :provision-grant (env/revoke-provision-grant! (:environment options) acting (:grant/id provision))
                        :invocation-grant (let [record (effect/read-record (effect-dir directory) (:effect/id scope))]
                                            (grant/revoke-stored! directory (:effect/grant-id record) :revocation/operator @now))
                        :provider-target (environment-protocol/deprovision! provider (:target workload))
                        :policy (publish-controls! r (:acting/tenant-id acting)
                                                   #(update % :approvals dissoc (:effect/id scope)))))))
          (is (= (if (= :policy fence) 503 403) (:status (handler (fixture/post token fixture/turn)))))
          (when (= :policy fence)
            (is (= 403 (:status (handler (fixture/post token fixture/turn))))))
          (is (= :proposed (:effect/state (effect/read-record (effect-dir directory) (:effect/id scope)))))
          (is (empty? @calls)))))))

(deftest ^{:stratum 2} test-dispatch-locks-withdrawals-without-changing-authority-records
  (fixture/with-store
    (fn [directory]
      (let [{:keys [authority controls calls before-read!] :as r} (runtime directory)
            {:keys [credential acting] :as workload} (workload r)
            scope (approve! r workload fixture/turn #{:fixture/public})
            handler (gateway/hosted-handler authority profile)
            request #(fixture/post (:credential/token credential) fixture/turn)
            tenant (:acting/tenant-id acting)
            {:ledger/keys [revision entry]} (store/read-entry controls (model/hosted-policy-key tenant))
            withdrawn (update entry :approvals dissoc (:effect/id scope))
            withdraw! #((:write-controls! authority) tenant revision withdrawn)
            revoke! #((:revoke-credential! authority) (:credential/id credential))
            reads (atom 0)
            writes (atom nil)
            original (store/entries controls)]
        (reset! before-read!
                (fn [_]
                  (when (= 3 (swap! reads inc))
                    (reset! writes (deref (future [(withdraw!) (revoke!)]) 2000 [])))))
        (is (= 200 (:status (handler (request)))))
        (is (= (repeat 2 :anomalies.execution-grant/admission-busy) (map anomaly/subtype @writes)))
        (is (= original (store/entries controls)))
        (is (= {:ledger/revision (inc revision)} (withdraw!)))
        (is (= 403 (:status (handler (request)))))
        (is (= 1 (count @calls)))))))

(deftest ^{:stratum 2} test-a-policy-refresh-cannot-reopen-a-spend
  (fixture/with-store
    (fn [directory]
      (let [{:keys [authority calls] :as r} (runtime directory)
            {:keys [credential acting binding] :as a} (workload r)
            b (workload r)
            handler (gateway/hosted-handler authority profile)
            v2 (assoc profile :model/policy-revision "fixture-r2")
            next-body (assoc fixture/turn "instructions" "new fixture context")
            first-scope (approve! r a fixture/turn #{:fixture/public})]
        (is (= 200 (:status (handler (fixture/post (:credential/token credential) fixture/turn)))))
        (publish-controls! r (:acting/tenant-id acting)
                           #(assoc-in % [:policy :policy/revision] "fixture-r2"))
        (let [refreshed ((:issue-credential! authority) acting binding v2)
              token (:credential/token refreshed)
              retry-scope (approve! r a v2 fixture/turn #{:fixture/public})]
          (is (= (:effect/id first-scope) (:effect/id retry-scope)))
          (let [retry (handler (fixture/post token fixture/turn))]
            (is (= 409 (:status retry)))
            (is (= (str (:effect/id first-scope)) (get-in retry [:headers "x-miniforge-effect-id"]))))
          (approve! r a v2 next-body #{:fixture/public})
          (is (= 200 (:status (handler (fixture/post token next-body))))))
        (approve! r b fixture/turn #{:fixture/public})
        (is (= 200 (:status (handler (fixture/post (get-in b [:credential :credential/token]) fixture/turn)))))
        (is (= 3 (count @calls)))))))

(deftest ^{:stratum 2} test-release-keeps-dispatch-until-settlement
  (fixture/with-store
    (fn [directory]
      (let [{:keys [authority options calls respond! receipts] :as r} (runtime directory)
            {:keys [credential acting lease provision request] :as workload} (workload r)
            token (:credential/token credential)
            scope (approve! r workload fixture/turn #{:fixture/public})
            handler (gateway/hosted-handler authority profile)]
        (reset! respond!
                (fn [_]
                  (is (= :outcome/uncertain (:call/outcome (env/release! (:environment options) acting lease))))
                  (is (= :outcome/uncertain (:call/outcome (env/release! (:environment options) acting lease))))
                  (is (= [:step/verified :step/admitted-calls-ended]
                         (mapv :step/name (:receipt/steps (last @receipts)))))
                  (is (anomaly/anomaly? (env/acquire! (:environment options) acting provision request)))
                  (let [released (last (filter #(= :environment/release (:receipt/operation %)) @receipts))]
                    (is (= [:step/verified :step/admitted-calls-ended] (mapv :step/name (:receipt/steps released)))))
                  (is (= :committing (:effect/state (effect/read-record (effect-dir directory) (:effect/id scope)))))
                  nil))
        (let [unknown (handler (fixture/post token fixture/turn))]
          (is (= 502 (:status unknown)))
          (is (= (str (:effect/id scope)) (get-in unknown [:headers "x-miniforge-effect-id"]))))
        (is (= :unknown-outcome (:effect/state (effect/read-record (effect-dir directory) (:effect/id scope)))))
        (is (some #(and (= :environment/model-dispatch (:receipt/operation %))
                        (= :outcome/uncertain (:receipt/outcome %))
                        (= (:effect/id scope) (:receipt/effect-id %))) @receipts))
        (is (= 403 (:status (handler (fixture/post token fixture/turn)))))
        (is (= :outcome/applied (:call/outcome (env/release! (:environment options) acting lease))))
        (is (= 1 (count @calls)))))))

(deftest ^{:stratum 2} test-release-clears-an-admission-with-no-owner
  (fixture/with-store
    (fn [directory]
      (let [{:keys [options receipts] :as r} (runtime directory)
            {:keys [acting lease]} (workload r)
            environment (:environment options)
            id (random-uuid)
            lost (anomaly/anomaly :timeout "fixture response lost" {:call/may-still-run? true})]
        (is (= lost (env/model-dispatch! environment acting lease id (fn [_ _ _ _] lost))))
        (is (= :outcome/uncertain (:call/outcome (env/cancel! environment acting lease))))
        (let [other (assoc-in environment [:controller/model-authority :store/lock-domain] (random-uuid))
              replacement (assoc-in other [:controller/model-authority :store/verify-owner-gone!]
                                    #(= id (:effect/id %)))]
          (is (= :outcome/uncertain (:call/outcome (env/release! other acting lease))))
          (is (= :outcome/applied (:call/outcome (env/release! replacement acting lease)))))
        (is (= :outcome/applied (:receipt/outcome (last @receipts))))
        (is (nil? (effect/read-record (effect-dir directory) id)))))))

(deftest ^{:stratum 2} test-admission-rechecks-deadlines-after-the-final-policy-read
  (doseq [[session-ttl elapsed] [[10 11] [180 31]]]
    (fixture/with-store
      (fn [directory]
        (let [{:keys [authority now calls before-read!] :as r} (runtime directory)
              {:keys [credential] :as workload} (workload r session-ttl)
              scope (approve! r workload fixture/turn #{:fixture/public})
              handler (gateway/hosted-handler authority profile)
              reads (atom 0)]
          (reset! before-read! (fn [_]
                                 (when (= 3 (swap! reads inc))
                                   (swap! now #(.plusSeconds ^Instant % elapsed)))))
          (is (= 403 (:status (handler (fixture/post (:credential/token credential) fixture/turn)))))
          (is (= :proposed (:effect/state (effect/read-record (effect-dir directory) (:effect/id scope)))))
          (is (empty? @calls)))))))

(deftest ^{:stratum 2} test-dispatch-rechecks-the-target-after-its-final-control-read
  (doseq [hook [:final-read :lease-read :lease-write]]
    (fixture/with-store
      (fn [directory]
        (let [{:keys [authority provider calls before-read! on-lease-read! on-lease-write!] :as r} (runtime directory)
              {:keys [credential target] :as workload} (workload r)
              scope (approve! r workload fixture/turn #{:fixture/public})
              handler (gateway/hosted-handler authority profile)
              reads (atom 0)
              delete! #(environment-protocol/deprovision! provider target)]
          (case hook
            :final-read (reset! before-read! (fn [_] (when (= 3 (swap! reads inc)) (delete!))))
            :lease-read (reset! before-read!
                                (fn [_]
                                  (when (= 3 (swap! reads inc))
                                    (reset! on-lease-read! (fn [_] (delete!))))))
            :lease-write (reset! on-lease-write!
                                 (fn [entry]
                                   (when (some #(= :checking (:admission/spend-state %)) (vals (:entry/admissions entry)))
                                     (delete!)))))
          (is (= 403 (:status (handler (fixture/post (:credential/token credential) fixture/turn)))))
          (is (= :proposed (:effect/state (effect/read-record (effect-dir directory) (:effect/id scope)))))
          (is (empty? @calls)))))))

(deftest ^{:stratum 2} test-cancel-fences-the-durable-model-claim
  (fixture/with-store
    (fn [directory]
      (let [{:keys [authority options calls before-read!] :as r} (runtime directory)
            {:keys [acting lease credential] :as workload} (workload r)
            scope (approve! r workload fixture/turn #{:fixture/public})
            handler (gateway/hosted-handler authority profile)
            reads (atom 0)]
        (reset! before-read! (fn [_]
                               (when (= 3 (swap! reads inc))
                                 (env/cancel! (:environment options) acting lease))))
        (is (= 403 (:status (handler (fixture/post (:credential/token credential) fixture/turn)))))
        (is (= :proposed (:effect/state (effect/read-record (effect-dir directory) (:effect/id scope)))))
        (is (empty? @calls))))))

(deftest ^{:stratum 2} test-cancel-during-final-observation-fences-model-spend
  (fixture/with-store
    (fn [directory]
      (let [{:keys [authority options calls before-read! observe-model!] :as r} (runtime directory)
            {:keys [acting lease credential] :as workload} (workload r)
            scope (approve! r workload fixture/turn #{:fixture/public})
            handler (gateway/hosted-handler authority profile)
            reads (atom 0)
            permit-reads (atom 0)]
        (reset! before-read! (fn [_] (swap! reads inc)))
        (reset! observe-model! (fn [seen timeout-ms]
                                 (when (and (= 3 @reads) (= 2 (swap! permit-reads inc)))
                                   (is (<= 1 timeout-ms 5000))
                                   (env/cancel! (:environment options) acting lease))
                                 seen))
        (is (= 403 (:status (handler (fixture/post (:credential/token credential) fixture/turn)))))
        (is (= 2 @permit-reads))
        (is (= :proposed (:effect/state (effect/read-record (effect-dir directory) (:effect/id scope)))))
        (is (empty? @calls))))))

(deftest ^{:stratum 2} test-readiness-timeout-releases-grant-admission-before-observer-cleanup
  (fixture/with-store
    (fn [directory]
      (let [{:keys [authority options calls before-read! observe-model!] :as r} (runtime directory)
            {:keys [acting credential provision] :as workload} (workload r 1)
            scope (approve! r workload fixture/turn #{:fixture/public})
            handler (gateway/hosted-handler authority profile)
            reads (atom 0)
            cleaning (promise)
            finish-cleanup (promise)]
        (reset! before-read! (fn [_] (swap! reads inc)))
        (reset! observe-model! (fn [seen timeout-ms]
                                 (when (= 3 @reads)
                                   (is (<= 1 timeout-ms 1000))
                                   (try (Thread/sleep 5000)
                                        (catch InterruptedException _
                                          (deliver cleaning true)
                                          (deref finish-cleanup 5000 nil))))
                                 seen))
        (try
          (is (= 503 (:status (handler (fixture/post (:credential/token credential) fixture/turn)))))
          (is (true? (deref cleaning 2000 nil)))
          (is (not (realized? finish-cleanup)))
          (is (= (:grant/id provision)
                 (:revocation/grant-id (env/revoke-provision-grant! (:environment options) acting (:grant/id provision)))))
          (is (= :proposed (:effect/state (effect/read-record (effect-dir directory) (:effect/id scope)))))
          (is (empty? @calls))
          (finally (deliver finish-cleanup true)))))))

(deftest ^{:stratum 2} test-unreadable-hosted-marker-cannot-block-provision-revocation
  (fixture/with-store
    (fn [directory]
      (let [{:keys [authority options calls] :as r} (runtime directory)
            {:keys [acting credential provision] :as workload} (workload r)
            handler (gateway/hosted-handler authority profile)]
        (approve! r workload fixture/turn #{:fixture/public})
        (spit (io/file directory "grants" ".admission-store.edn") "{")
        (is (= 503 (:status (handler (fixture/post (:credential/token credential) fixture/turn)))))
        (let [revoked (env/revoke-provision-grant! (:environment options) acting (:grant/id provision))]
          (is (= (:grant/id provision) (:revocation/grant-id revoked)))
          (is (= :outcome/applied (:revocation/outcome revoked)))
          (is (= :revocation/operator (:grant/revocation-reason (grant/current directory (:grant/id provision))))))
        (is (empty? @calls))))))

(deftest ^{:stratum 2} test-replaced-grant-directory-cannot-acknowledge-hosted-withdrawals
  (fixture/with-store
    (fn [directory]
      (let [{:keys [authority controls] :as r} (runtime directory)
            {:keys [acting credential]} (workload r)
            tenant (:acting/tenant-id acting)
            key (model/hosted-policy-key tenant)
            {:ledger/keys [revision entry]} (store/read-entry controls key)
            grants (io/file directory "grants")
            before (store/entries controls)]
        (is (.renameTo grants (io/file directory "original-grants")))
        (is (.mkdir grants))
        (is (= :unavailable (:anomaly/type ((:write-controls! authority) tenant revision (assoc entry :approvals {})))))
        (is (= :unavailable (:anomaly/type ((:revoke-credential! authority) (:credential/id credential)))))
        (let [original (ledger/file-ledger (str (io/file directory "original-grants" "model-controls")))]
          (is (= entry (:ledger/entry (store/read-entry original key))))
          (is (= before (store/entries original))))))))

(deftest ^{:stratum 2} test-dispatch-refuses-storage-replacement-during-target-observation
  (fixture/with-store
    (fn [directory]
      (let [{:keys [authority calls before-read! observe-model!] :as r} (runtime directory)
            {:keys [credential] :as workload} (workload r)
            scope (approve! r workload fixture/turn #{:fixture/public})
            handler (gateway/hosted-handler authority profile)
            reads (atom 0)
            original (io/file directory "original-model-effects")]
        (reset! before-read! (fn [_] (swap! reads inc)))
        (reset! observe-model! (fn [seen _]
                                 (when (= 3 @reads)
                                   (reset! observe-model! (fn [result _] result))
                                   (is (.renameTo (io/file (effect-dir directory)) original))
                                   (is (.mkdir (io/file (effect-dir directory)))))
                                 seen))
        (is (= 403 (:status (handler (fixture/post (:credential/token credential) fixture/turn)))))
        (is (= :proposed (:effect/state (effect/read-record original (:effect/id scope)))))
        (is (nil? (effect/read-record (effect-dir directory) (:effect/id scope))))
        (is (empty? @calls))))))

(deftest ^{:stratum 2} test-model-claim-refuses-replaced-provision-grant-lock
  (fixture/with-store
    (fn [directory]
      (let [{:keys [authority calls before-read! observe-model!] :as r} (runtime directory)
            {:keys [credential provision] :as workload} (workload r)
            scope (approve! r workload fixture/turn #{:fixture/public})
            handler (gateway/hosted-handler authority profile)
            reads (atom 0)
            lock (io/file directory "grants" (str (:grant/id provision) ".admission.lock"))]
        (reset! before-read! (fn [_] (swap! reads inc)))
        (reset! observe-model! (fn [seen _]
                                 (when (= 3 @reads)
                                   (reset! observe-model! (fn [result _] result))
                                   (is (.renameTo lock (io/file directory "original-provision-lock")))
                                   (spit lock ""))
                                 seen))
        (is (= 403 (:status (handler (fixture/post (:credential/token credential) fixture/turn)))))
        (is (= :proposed (:effect/state (effect/read-record (effect-dir directory) (:effect/id scope)))))
        (is (empty? @calls))))))

(deftest ^{:stratum 2} test-bearer-issuance-checks-provider-generation
  (fixture/with-store
    (fn [directory]
      (let [{:keys [authority observe-model!] :as r} (runtime directory)
            {:keys [acting binding]} (workload r)]
        (reset! observe-model! (fn [seen _] (update seen :observed/generation inc)))
        (is (= :unauthorized
               (:anomaly/type ((:issue-credential! authority) acting binding profile))))))))

(deftest ^{:stratum 2} test-authorized-retry-can-recover-the-effect-id
  (fixture/with-store
    (fn [directory]
      (let [{:keys [authority options respond! calls] :as r} (runtime directory)
            {:keys [credential acting] :as workload} (workload r)
            scope (approve! r workload fixture/turn #{:fixture/public})
            unavailable-receipt! (fn [_] (throw (ex-info "fixture receipt sink unavailable" {})))
            original-emit! (get-in options [:environment :controller/emit!])
            emit! (fn [receipt]
                    (if (= :environment/model-dispatch (:receipt/operation receipt))
                      (unavailable-receipt! receipt)
                      (original-emit! receipt)))
            gateway-authority (model/hosted-authority (assoc-in options [:environment :controller/emit!] emit!))
            handler (gateway/hosted-handler gateway-authority profile)
            token (:credential/token credential)
            id (str (:effect/id scope))
            tenant (:acting/tenant-id acting)
            refreshed (assoc profile :model/policy-revision "fixture-r2")]
        (reset! respond! (constantly nil))
        (let [unknown (handler (fixture/post token fixture/turn))]
          (is (= 502 (:status unknown)))
          (is (= id (get-in unknown [:headers "x-miniforge-effect-id"]))))
        (let [retry (handler (fixture/post token fixture/turn))]
          (is (= 409 (:status retry)))
          (is (= id (get-in retry [:headers "x-miniforge-effect-id"]))))
        (publish-controls! r tenant #(assoc-in % [:policy :policy/revision] "fixture-r2"))
        (approve! r workload refreshed fixture/turn #{:fixture/public})
        (let [renewed ((:issue-credential! authority) acting (:binding workload) refreshed)
              retry (handler (fixture/post (:credential/token renewed) fixture/turn))]
          (is (= 409 (:status retry)))
          (is (= id (get-in retry [:headers "x-miniforge-effect-id"]))))
        (is (= 1 (count @calls)))))))

(deftest ^{:stratum 2} test-authorized-retry-retains-the-id-after-expiry-before-delivery
  (fixture/with-store
    (fn [directory]
      (let [{:keys [authority options now calls] :as r} (runtime directory)
            {:keys [acting binding credential] :as workload} (workload r)
            id (:effect/id (approve! r workload fixture/turn #{:fixture/public}))
            stale-gateway-clock (constantly @now)
            independent (model/hosted-authority (assoc options :clock stale-gateway-clock))
            handler (gateway/hosted-handler independent profile)
            confirm! durability/confirm!
            spend-file (io/file (effect-dir directory) (str id ".edn"))]
        (with-redefs [durability/confirm! (fn [file]
                                            (let [result (confirm! file)]
                                              (when (and (= spend-file file)
                                                         (= :committing (:effect/state (effect/read-record (effect-dir directory) id))))
                                                (swap! now #(.plusSeconds ^Instant % 6)))
                                              result))]
          (is (= 403 (:status (handler (fixture/post (:credential/token credential) fixture/turn))))))
        (is (= :failed (:effect/state (effect/read-record (effect-dir directory) id))))
        (let [renewed ((:issue-credential! authority) acting binding profile)
              retry (handler (fixture/post (:credential/token renewed) fixture/turn))]
          (is (= 409 (:status retry)))
          (is (= (str id) (get-in retry [:headers "x-miniforge-effect-id"]))))
        (is (empty? @calls))))))

(deftest ^{:stratum 2} test-bearers-require-an-admitted-launch-and-the-shared-effect-store
  (fixture/with-store
    (fn [directory]
      (let [{:keys [authority options] :as r} (runtime directory)
            {:keys [acting binding]} (workload r)
            issue! (:issue-credential! authority)]
        (is (nil? (model/hosted-authority (assoc options :effect-directory (str directory "/split-effects")))))
        (is (= (effect-dir directory) (get-in authority [:ports :effect-directory])))
        (is (= :conflict (:anomaly/type ((:record-launch! authority) binding (assoc profile :model/id "other-fixture-model")))))
        (is (= :unauthorized (:anomaly/type (issue! acting (update binding :worker/attempt inc) profile))))
        (is (= :unauthorized (:anomaly/type (issue! acting binding (assoc profile :model/id "other-fixture-model")))))))))

(deftest ^{:stratum 2} test-reconciliation-waits-for-the-dispatch-owner
  (fixture/with-store
    (fn [directory]
      (let [{:keys [authority respond! now options] :as r} (runtime directory)
            {:keys [credential] :as workload} (workload r)
            id (:effect/id (approve! r workload fixture/turn #{:fixture/public}))
            reconcile! (:reconcile! authority)
            probes (atom 0)
            probe! (fn [_] (swap! probes inc) {:effect/observed {:model/provider-id "resp_hosted"} :effect/matched? true})
            handler (gateway/hosted-handler authority profile)]
        (reset! respond!
                (fn [_]
                  (is (= :conflict (:anomaly/type (reconcile! id probe! @now))))
                  (is (= :conflict (:anomaly/type (effect/reconcile! (effect-dir directory) {:effect/id id} probe! @now))))
                  nil))
        (is (= 502 (:status (handler (fixture/post (:credential/token credential) fixture/turn)))))
        (is (= 0 @probes))
        (let [away (model/hosted-authority
                    (assoc-in options [:environment :controller/model-authority :store/lock-domain] (random-uuid)))]
          (is (= :unavailable (:anomaly/type ((:reconcile! away) id probe! @now))))
          (is (= 0 @probes)))
        (let [settled (reconcile! id probe! @now)]
          (is (= :reconciled (:effect/state settled)))
          (is (= settled (reconcile! id probe! @now))))
        (let [retried (handler (fixture/post (:credential/token credential) fixture/turn))]
          (is (= 409 (:status retried)))
          (is (= (str id) (get-in retried [:headers "x-miniforge-effect-id"]))))
        (is (= 1 @probes))))))

(deftest ^{:stratum 2} test-reconciliation-confirms-a-saved-provider-answer
  (fixture/with-store
    (fn [directory]
      (let [{:keys [authority calls now] :as r} (runtime directory)
            {:keys [credential] :as workload} (workload r)
            id (:effect/id (approve! r workload fixture/turn #{:fixture/public}))
            handler (gateway/hosted-handler authority profile)
            confirm! durability/confirm!
            spend-file (io/file (effect-dir directory) (str id ".edn"))
            probe! (fn [_] (throw (ex-info "provider answer is already stored" {})))]
        (with-redefs [durability/confirm! (fn [file]
                                            (if (and (= spend-file file)
                                                     (= :succeeded (:effect/state (effect/read-record (effect-dir directory) id))))
                                              (anomaly/anomaly :fault "fixture confirmation unavailable" {})
                                              (confirm! file)))]
          (let [response (handler (fixture/post (:credential/token credential) fixture/turn))]
            (is (= 502 (:status response)))
            (is (= (str id) (get-in response [:headers "x-miniforge-effect-id"])))))
        (is (= :succeeded (:effect/state ((:reconcile! authority) id probe! @now))))
        (is (= 1 (count @calls)))))))

(deftest ^{:stratum 2} test-dispatch-recovers-from-claim-publication-sync-failure
  (doseq [placed? [false true]]
    (fixture/with-store
      (fn [directory]
        (let [{:keys [authority calls] :as r} (runtime directory)
              {:keys [credential] :as workload} (workload r)
              id (:effect/id (approve! r workload fixture/turn #{:fixture/public}))
              handler (gateway/hosted-handler authority profile)
              request #(fixture/post (:credential/token credential) fixture/turn)
              publish! durability/publish-bytes!
              spend-dir (io/file (effect-dir directory))
              fail! #(throw (ex-info "fixture claim sync failure" {}))]
          (with-redefs [durability/publish-bytes! (fn [file bytes place!]
                                                    (if (and (= spend-dir (.getParentFile ^java.io.File file))
                                                             (str/includes? (String. ^bytes bytes "UTF-8") ":effect/state :committing"))
                                                      (publish! file bytes #(do (when placed? (place!)) (fail!)))
                                                      (publish! file bytes place!)))]
            (let [response (handler (request))]
              (is (= (if placed? 403 503) (:status response)))
              (when placed? (is (= (str id) (get-in response [:headers "x-miniforge-effect-id"]))))))
          (is (= (if placed? :failed :proposed) (:effect/state (effect/read-record (effect-dir directory) id))))
          (is (empty? @calls)))))))

(deftest ^{:stratum 2} test-hosted-confirmation-requires-the-exact-spend-record
  (doseq [[state expected-calls] [[:committing 0] [:succeeded 1]]]
    (fixture/with-store
      (fn [directory]
        (let [{:keys [authority calls] :as r} (runtime directory)
              {:keys [credential] :as workload} (workload r)
              id (:effect/id (approve! r workload fixture/turn #{:fixture/public}))
              handler (gateway/hosted-handler authority profile)
              confirm! durability/confirm!
              spend-file (io/file (effect-dir directory) (str id ".edn"))]
          (with-redefs [durability/confirm! (fn [file]
                                              (let [result (confirm! file)]
                                                (when (and (= spend-file file)
                                                           (= state (:effect/state (effect/read-record (effect-dir directory) id))))
                                                  (spit file (str/replace (slurp file) (str ":effect/state " state)
                                                                          ":effect/state :unknown-outcome")))
                                                result))]
            (let [response (handler (fixture/post (:credential/token credential) fixture/turn))]
              (is (= 502 (:status response)))
              (is (= (str id) (get-in response [:headers "x-miniforge-effect-id"])))))
          (is (= :unknown-outcome (:effect/state (effect/read-record (effect-dir directory) id))))
          (is (= expected-calls (count @calls))))))))

(deftest ^{:stratum 2} test-a-restored-proposal-cannot-switch-authority-stores
  (fixture/with-store
    (fn [directory]
      (let [{:keys [authority now calls] :as r} (runtime directory)
            {:keys [credential] :as workload} (workload r)
            token (:credential/token credential)
            id (:effect/id (approve! r workload fixture/turn #{:fixture/public}))
            input (gateway/normalize-request profile fixture/turn)
            handler (gateway/hosted-handler authority profile)
            source (str directory "/different-store")
            filename (str id ".edn")]
        ((:prepare! authority) token profile input)
        (let [{:effect/keys [grant-id envelope-id envelope proposal]} (effect/read-record (effect-dir directory) id)]
          (is (= id (:effect/id (effect/save-signed-proposal! source nil
                                                              {:effect-id id :effect-class :effect/spend :grant-id grant-id
                                                               :owner-store-id (random-uuid) :envelope-id envelope-id
                                                               :envelope envelope :proposal proposal} @now)))))
        (io/copy (io/file source filename) (io/file (effect-dir directory) filename))
        (is (= 403 (:status (handler (fixture/post token fixture/turn)))))
        (is (nil? ((get-in authority [:ports :authenticate!]) token id)))
        (is (= :proposed (:effect/state (effect/read-record (effect-dir directory) id))))
        (is (empty? @calls))))))

(comment (test-hosted-workload-and-context-run-through-the-http-boundary))
