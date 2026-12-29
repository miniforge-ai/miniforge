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
(ns ai.miniforge.job-runner-environment.fixture
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.effect-transaction.interface :as effect]
   [ai.miniforge.worker-model.interface :as model]
   [ai.miniforge.job-runner.interface :as runner]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [is]])
  (:import [java.nio.file Files]
           [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} profile
  {:model/profile :native-codex-responses :model/destination :openai/responses
   :model/id "fixture-model" :model/policy-revision "fixture-v1" :model/max-input-chars 10000})

(def ^{:stratum 0} pid "4242.100")

(def ^{:stratum 0} deref-wait-ms
  "How long a test waits for work to finish. On a host that runs other suites
   a placement takes many seconds; a passing test never waits this long."
  60000)

(def ^{:stratum 0} readiness-wait-ms
  "How long the runtime's readiness probe may take, for the same reason."
  30000)

(defn ^{:stratum 0} authority-options
  "The part of a runner's options that builds its hosted authority."
  [options]
  (select-keys options [:environment :generate! :credential-ttl-seconds :readiness-wait-ms]))

(defn ^{:stratum 0} with-root [f]
  (let [root (.toFile (Files/createTempDirectory "job-placement" (make-array java.nio.file.attribute.FileAttribute 0)))]
    (try (f (.getCanonicalPath root))
         (finally (doseq [file (reverse (file-seq root))] (io/delete-file file true))))))

(defn- ^{:stratum 0} issue! [root acting kind scope now]
  (let [g (grant/issue {:principal (str (:acting/principal-id acting)) :effect-class kind
                        :scope scope :constraints {:constraint/max-count 1}
                        :expires-at (.plusSeconds ^Instant now 240)} now)]
    (grant/register! root g)
    g))

(defn ^{:stratum 0} submit [instance id resources claim!]
  (let [done (promise)]
    (is (= {:job-runner/run-id id}
           (runner/start! instance {:launch/run-id id
                                    :launch/workflow {:id "fixture" :version "1.0.0"}
                                    :launch/inputs {} :launch/resources resources
                                    :launch/claim! claim! :launch/finish! #(deliver done %)})))
    done))

(defn ^{:stratum 0} ledger-entries [root]
  (store/entries (env/file-ledger (grant/model-control-directory {:store/directory root}))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} fake-exec [commands command]
  (swap! commands conj command)
  (let [script (last (:exec/argv command))]
    {:exec/exit 0 :exec/stderr ""
     :exec/stdout (cond
                    (str/includes? script "; then p=$(") (str pid "\n")
                    (str/includes? script "if live; then") "0\n"
                    :else "")}))

(defn ^{:stratum 1} plan [root run-id resources]
  (let [tenant (random-uuid) principal (random-uuid) task (random-uuid)
        now (Instant/now)
        acting {:acting/tenant-id tenant :acting/principal-id principal :acting/established-at (str now)}
        digest (apply str (repeat 64 "a"))]
    {:acting acting :attempt 1 :prompt "Write a fixture"
     :config {:config/worker :worker/codex :config/workdir "/work" :config/model (:model/id profile)}
     :request {:environment/contract-version env/contract-version
               :environment/tenant-id tenant :environment/principal-id principal
               :environment/run-id run-id :environment/task-id task
               :environment/template-hash digest :environment/policy-hash digest
               :environment/isolation :isolation/dedicated-kernel
               :environment/limits {:limits/cpu-millicores (get resources :cpu-millicores 500)
                                    :limits/memory-mib (get resources :memory-mib 512)
                                    :limits/ephemeral-storage-mib 1024}
               :environment/expires-at (.plusSeconds now 120)}
     :provision-grant (issue! root acting :effect/provision
                              {:environment/tenant-id tenant :environment/run-id run-id :environment/task-id task} now)
     :spend-grant (issue! root acting :effect/spend
                          {:worker/tenant-id tenant :worker/run-id run-id :worker/task-id task} now)}))

(defn ^{:stratum 1} approve! [root authority acting binding input]
  (let [scope (model/hosted-scope binding profile input)
        grant (issue! root acting :effect/spend scope (Instant/now))
        approval {:context/scope scope :context/labels #{:fixture/public} :context/grant-id (:grant/id grant)}
        envelope (effect/sign-envelope {:envelope/id (random-uuid) :envelope/decision :allow
                                        :envelope/model-approval-sha256 (model/hosted-approval-digest approval)})]
    ((:write-controls! authority) (:acting/tenant-id acting) nil
                                  {:policy {:policy/revision (:model/policy-revision profile)
                                            :policy/destinations {[:openai/responses (:model/id profile)] #{:fixture/public}}}
                                   :approvals {(:effect/id scope) {:approval approval :envelope envelope}}})
    (:effect/id scope)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} runtime [root & [answer!]]
  (let [commands (atom []) receipts (atom [])
        provider (env/fake-provider {:fake/exec-fn (fn [command]
                                                     (let [answer (fake-exec commands command)]
                                                       (if answer! (answer! command answer) answer)))})
        pin (select-keys (grant/open-admission-store! root) [:store/id :store/backend :store/lock-domain])
        controller (env/create-controller {:provider provider :clock #(Instant/now)
                                           :emit! #(swap! receipts conj %) :persist! (constantly nil)
                                           :ledger (env/file-ledger (str root "/leases"))
                                           :model-grant-directory root :model-authority-pin pin})]
    {:commands commands :receipts receipts :environment controller :provider provider :pin pin
     :options {:environment controller :model-profile profile :gateway-url "https://fixture.invalid/v1"
               :credential-ttl-seconds 60 :generate! (constantly nil)
               :readiness-wait-ms readiness-wait-ms
               :placement! (fn [_ id _ resources] (plan root id resources))}}))
