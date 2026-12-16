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
   [ai.miniforge.agent-worker.interface :as worker]
   [ai.miniforge.effect-transaction.interface :as effect]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.worker-model-http.handler-test :as fixture]
   [ai.miniforge.worker-model-http.interface :as gateway]
   [ai.miniforge.worker-model.interface :as model]
   [clojure.string :as str]
   [clojure.test :refer [deftest is]])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} profile fixture/profile)

(defn- ^{:stratum 0} issue [acting class scope ^Instant now]
  (grant/issue {:principal (str (:acting/principal-id acting)) :effect-class class
                :scope scope :constraints {:constraint/max-count 1}
                :expires-at (.plusSeconds now 180)}
               now))

(defn- ^{:stratum 0} runtime [directory]
  (let [now (atom (Instant/parse "2026-12-15T12:00:00Z"))
        credentials (ledger/file-ledger (str directory "/credentials"))
        environment (env/create-controller
                     {:provider (env/fake-provider {}) :clock #(deref now)
                      :emit! (constantly nil) :persist! (constantly nil) :ledger (env/memory-ledger)
                      :current-grant (partial grant/current directory)})
        controls (ledger/file-ledger (str directory "/controls"))
        sources (model/hosted-ledger-sources controls)
        check-policy! (atom (fn [] nil))
        calls (atom [])
        options {:environment environment :credentials credentials :credential-ttl-seconds 30
                 :grant-directory directory :effect-directory directory :clock #(deref now)
                 :context! (:context! sources)
                 :policy! (fn [tenant] (@check-policy!) ((:policy! sources) tenant))
                 :generate! (fn [call] (swap! calls conj call) (fixture/answer "resp_hosted"))}]
    {:options options :now now :controls controls :check-policy! check-policy!
     :calls calls :authority (model/hosted-authority options)}))

(defn- ^{:stratum 0} put! [ledger k value]
  (let [{:ledger/keys [revision]} (store/read-entry ledger k)]
    (store/write-entry! ledger k revision value)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} workload [{:keys [options now controls authority]}]
  (let [{:keys [environment grant-directory]} options
        tenant (random-uuid) run (random-uuid) task (random-uuid)
        acting {:acting/tenant-id tenant :acting/principal-id (random-uuid) :acting/established-at (str @now)}
        provision (issue acting :effect/provision {:environment/tenant-id tenant :environment/run-id run} @now)
        spend (issue acting :effect/spend {:worker/tenant-id tenant :worker/run-id run :worker/task-id task} @now)
        digest (apply str (repeat 64 "a"))
        config {:config/worker :worker/codex :config/workdir "/fixture" :config/model (:model/id profile)}]
    (is (= (:grant/id provision) (:grant/id (grant/register! grant-directory provision))))
    (is (= (:grant/id spend) (:grant/id (grant/register! grant-directory spend))))
    (let [acquired (env/acquire! environment acting provision
                                 {:environment/contract-version env/contract-version :environment/tenant-id tenant
                                  :environment/principal-id (:acting/principal-id acting)
                                  :environment/run-id run :environment/task-id task
                                  :environment/template-hash digest :environment/policy-hash digest
                                  :environment/isolation :isolation/shared-kernel
                                  :environment/limits {:limits/cpu-millicores 500 :limits/memory-mib 512
                                                       :limits/ephemeral-storage-mib 1024}
                                  :environment/expires-at (.plusSeconds ^Instant @now 90)})
          lease (:environment/lease acquired)
          binding (worker/bind acting lease spend config 1)
          credential ((:issue-credential! authority) acting binding profile)]
      (put! controls [:worker-model/policy tenant]
            {:policy/revision (:model/policy-revision profile)
             :policy/destinations {[:openai/responses (:model/id profile)] #{:fixture/public}}})
      (is (string? (:credential/token credential)))
      {:lease lease :binding binding :acting acting :credential credential :spend spend :provision provision})))

(defn- ^{:stratum 1} approve! [{:keys [options now controls]} {:keys [binding acting]} body labels]
  (let [input (gateway/normalize-request profile body)
        scope (model/hosted-scope binding profile input)
        grant (issue acting :effect/spend scope @now)
        approval {:context/scope scope :context/labels labels :context/grant-id (:grant/id grant)}
        envelope (effect/sign-envelope {:envelope/id (random-uuid) :envelope/decision :allow
                                        :envelope/model-approval-sha256 (model/hosted-approval-digest approval)})]
    (is (= (:grant/id grant) (:grant/id (grant/register! (:grant-directory options) grant))))
    (put! controls [:worker-model/context (:effect/id scope)] {:approval approval :envelope envelope})
    scope))

;------------------------------------------------------------------------------ Layer 2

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
        (let [record (effect/read-record directory (:effect/id scope))]
          (is (= :succeeded (:effect/state record)))
          (is (= {:model/provider-id "resp_hosted"} (:effect/observed record)))
          (is (not (str/includes? (pr-str record) "fixture context"))))
        (let [reopened (model/hosted-authority (assoc options :credentials
                                                    (ledger/file-ledger (str directory "/credentials"))))
              retry (gateway/hosted-handler reopened profile)
              rotated ((:issue-credential! reopened) (:acting a) (:binding a) profile)]
          (is (= 409 (:status (retry (fixture/post token body)))))
          (is (= 409 (:status (retry (fixture/post (:credential/token rotated) body)))))
          (is (not (str/includes? (pr-str (store/entries (:credentials options))) token))))
        (is (= 1 (count @calls)))))))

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
              approval-key [:worker-model/context (:effect/id scope)]
              policy-key [:worker-model/policy tenant]
              approval (:ledger/entry (store/read-entry controls approval-key))
              policy (:ledger/entry (store/read-entry controls policy-key))]
          (put! controls approval-key (assoc-in approval [:envelope :envelope/id] (random-uuid)))
          (is (= 403 (:status (handler (fixture/post token fixture/turn)))))
          (put! controls approval-key approval)
          (put! controls policy-key (assoc policy :policy/revision "fixture-r2"))
          (is (= 403 (:status (handler (fixture/post token fixture/turn))))))
        (is (empty? @calls))))))

(deftest ^{:stratum 2} test-live-revocation-cancellation-and-expiry-fence-dispatch
  (doseq [fence [:revocation :lease :expiry :launch-grant :provision-grant]]
    (fixture/with-store
      (fn [directory]
        (let [{:keys [authority options calls check-policy! now] :as r} (runtime directory)
              {:keys [credential acting lease spend provision] :as workload} (workload r)
              scope (approve! r workload fixture/turn #{:fixture/public})
              handler (gateway/hosted-handler authority profile)
              token (:credential/token credential)
              reads (atom 0)]
          (reset! check-policy!
                  (fn []
                    (when (= 3 (swap! reads inc))
                      (case fence
                        :revocation ((:revoke-credential! authority) (:credential/id credential))
                        :lease (env/cancel! (:environment options) acting lease)
                        :expiry (swap! now #(.plusSeconds ^Instant % 30))
                        :launch-grant (grant/revoke-stored! directory (:grant/id spend) :revocation/operator @now)
                        :provision-grant (grant/revoke-stored! directory (:grant/id provision) :revocation/operator @now)))))
          (is (= 403 (:status (handler (fixture/post token fixture/turn)))))
          (is (= :failed (:effect/state (effect/read-record directory (:effect/id scope)))))
          (is (empty? @calls)))))))

(deftest ^{:stratum 2} test-policy-is-rechecked-after-provider-readiness
  (fixture/with-store
    (fn [directory]
      (let [{:keys [authority controls calls] :as r} (runtime directory)
            {:keys [credential acting] :as workload} (workload r)
            _ (approve! r workload fixture/turn #{:fixture/public})
            lease! (get-in authority [:ports :current-lease!])
            after-ready (fn [binding acting-context]
                          (let [lease (lease! binding acting-context)]
                            (put! controls [:worker-model/policy (:acting/tenant-id acting)]
                                  {:policy/revision "fixture-r2" :policy/destinations {}})
                            lease))
            handler (gateway/hosted-handler (assoc-in authority [:ports :current-lease!] after-ready) profile)]
        (is (= 403 (:status (handler (fixture/post (:credential/token credential) fixture/turn)))))
        (is (empty? @calls))))))

(comment (test-hosted-workload-and-context-run-through-the-http-boundary))
