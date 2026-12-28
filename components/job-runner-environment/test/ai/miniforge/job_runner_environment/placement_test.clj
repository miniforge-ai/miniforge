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
(ns ai.miniforge.job-runner-environment.placement-test
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-worker.interface :as worker]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.file-durability.interface :as durability]
   [ai.miniforge.job-runner.interface :as runner]
   [ai.miniforge.job-runner-environment.fixture :as fixture]
   [ai.miniforge.job-runner-environment.interface :as hosted]
   [ai.miniforge.worker-model.interface :as model]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-native-placement-and-credential-delivery
  (fixture/with-root
    (fn [root]
      (let [{:keys [commands receipts environment options]} (fixture/runtime root)
            started (atom nil)
            input "fixture context"
            authority (model/hosted-authority (fixture/authority-options options))
            id (random-uuid)
            instance (hosted/environment-runner
                      (assoc options :load-workflow identity
                             :run-placed! (fn [_ run-id _ placement]
                                            (reset! started (assoc placement :run-id run-id))
                                            (let [token (str/trim (:exec/stdin (first (filter :exec/stdin @commands))))
                                                  binding (get-in placement [:session :session/binding])
                                                  effect-id (fixture/approve! root authority (:acting placement) binding input)]
                                              (is (= effect-id (:model/effect-id ((:prepare! authority) token fixture/profile input))))
                                              (is (= [binding] (mapv :placement/binding ((:pending-placements authority))))))
                                            (is (= :state/completed
                                                   (:status/state (worker/inspect (:worker-controller placement)
                                                                                  (:acting placement) (:session placement)))))
                                            (is (= [] (worker/persist-artifacts! (:worker-controller placement)
                                                                                 (:acting placement) (:session placement))))
                                            :completed)))]
        (try
          (is (= :completed (deref (fixture/submit instance id {:cpu-millicores 250 :memory-mib 300} (constantly true)) fixture/deref-wait-ms :timeout)))
          (let [{:keys [acting lease session]} @started
                binding (:session/binding session)
                launches (filter :exec/stdin @commands)
                token (str/trim (:exec/stdin (first launches)))
                key (model/hosted-launch-key binding)
                rows (fixture/ledger-entries root)]
            (is (= id (:worker/run-id binding) (:lease/run-id lease)))
            (is (= (:lease/environment-uid lease) (:worker/environment-uid binding)))
            (is (= :worker/codex (:session/worker session)))
            (is (= 1 (count launches)))
            (is (re-matches #"[A-Za-z0-9_-]{43}" token))
            (let [script (last (:exec/argv (first launches)))]
              (is (str/includes? script "MINIFORGE_MODEL_TOKEN=\"$mf_model_token\" exec"))
              (is (str/includes? script "<&3 3<&-"))
              (is (not (str/includes? script "export MINIFORGE_MODEL_TOKEN"))))
            (is (not (str/includes? (pr-str (map :exec/argv @commands)) token)))
            (is (not (str/includes? (pr-str [@receipts rows @started]) token)))
            (is (= binding (get-in (some #(when (= key (:ledger/key %)) %) rows) [:ledger/entry :launch/binding])))
            (is (some #(true? (get-in % [:ledger/entry :ai.miniforge.worker-model.workload-credential/revoked])) rows))
            (is (nil? (:model/effect-id ((:prepare! authority) token fixture/profile input))))
            (is (empty? ((:pending-placements authority))))
            (let [active (env/active-lease environment acting lease)]
              (is (or (nil? active) (anomaly/anomaly? active)))))
          (finally (runner/shutdown! instance)))))))

(deftest ^{:stratum 0} test-independent-gateway-refuses-placement-bearer-on-replacement-lease-store
  (fixture/with-root
    (fn [root]
      (let [{:keys [options commands environment]} (fixture/runtime root)
            authority-options (fixture/authority-options options)
            authority (model/hosted-authority authority-options)
            input "fixture context"
            invoked? (atom false)
            instance (hosted/environment-runner
                      (assoc options :load-workflow identity
                             :run-placed! (fn [_ _ _ placement]
                                            (let [token (str/trim (:exec/stdin (first (filter :exec/stdin @commands))))
                                                  binding (get-in placement [:session :session/binding])
                                                  effect-id (fixture/approve! root authority (:acting placement) binding input)
                                                  replacement (io/file root "replacement-leases")]
                                              (is (= effect-id (:model/effect-id ((:prepare! authority) token fixture/profile input))))
                                              (let [auth ((get-in authority [:ports :authenticate!]) token effect-id)
                                                    proposal (assoc (model/proposal fixture/profile auth input) :effect/id effect-id)]
                                                (is (and (map? auth) (not (anomaly/anomaly? auth))))
                                                (is (.mkdir replacement))
                                                (doseq [file (.listFiles (io/file root "leases")) :when (.isFile file)]
                                                  (io/copy file (io/file replacement (.getName file))))
                                                (let [peer (model/hosted-authority
                                                            (assoc authority-options :environment (assoc environment :controller/ledger (env/file-ledger (str replacement)))
                                                                   :generate! (fn [& _] (reset! invoked? true))))]
                                                  (is (anomaly/anomaly? ((:prepare! peer) token fixture/profile input)))
                                                  (is (anomaly/anomaly? (model/invoke! (:ports peer) fixture/profile token {:model/effect-id effect-id :model/input input})))
                                                  (is (anomaly/anomaly? ((get-in peer [:ports :admit!]) token auth proposal (fn [& _] (reset! invoked? true)))))
                                                  (is (false? @invoked?)))))
                                            :completed)))]
        (try
          (is (= :completed (deref (fixture/submit instance (random-uuid) {} (constantly true)) fixture/deref-wait-ms :timeout)))
          (finally (runner/shutdown! instance)))))))

(deftest ^{:stratum 0} test-definite-no-workload-proof-settles-recovery-but-missing-row-does-not
  (fixture/with-root
    (fn [root]
      (let [{:keys [options environment]} (fixture/runtime root)
            environment (assoc environment :controller/provider (env/fake-provider {:fake/fail-step :step/namespace}))
            authority (model/hosted-authority (assoc (fixture/authority-options options) :environment environment))
            {:keys [acting request attempt config spend-grant provision-grant]} (fixture/plan root (random-uuid) {})]
        (is (true? ((:placement-ready? authority))))
        (let [pinned (env/pin-lease-controller environment ((:lease-store-pin! authority)))
              {:placement/keys [id request]} ((:begin-placement! authority) acting request attempt config (:grant/id spend-grant))
              handoff (first ((:pending-placements authority)))]
          (is (not (hosted/recover-placement! environment authority handoff)))
          (is (not (env/placement-absent? pinned acting request)))
          (is (anomaly/anomaly? (env/acquire! pinned acting provision-grant request)))
          (is (true? (env/placement-absent? pinned acting request)))
          (is (= id (:placement/id handoff)))
          (is (hosted/recover-placement! environment authority handoff))
          (is (empty? ((:pending-placements authority)))))))))

(deftest ^{:stratum 0} test-refuses-foreign-run-and-resource-mismatch-before-launch
  (doseq [mutate [(fn [p] (assoc-in p [:request :environment/run-id] (random-uuid)))
                  (fn [p] (assoc-in p [:request :environment/limits :limits/cpu-millicores] 999))
                  (fn [p] (assoc-in p [:config :config/worker] :worker/claude))]]
    (fixture/with-root
      (fn [root]
        (let [{:keys [options commands receipts]} (fixture/runtime root)
              instance (hosted/environment-runner
                        (assoc options :load-workflow identity
                               :placement! (fn [_ id _ resources] (mutate (fixture/plan root id resources)))
                               :run-placed! (fn [& _] (throw (AssertionError. "worker must not start")))))]
          (try
            (is (= :failed (deref (fixture/submit instance (random-uuid) {:cpu-millicores 250} (constantly true)) fixture/deref-wait-ms :timeout)))
            (is (empty? @commands))
            (is (empty? @receipts))
            (finally (runner/shutdown! instance))))))))

(deftest ^{:stratum 0} test-incomplete-native-work-is-not-acknowledged-as-complete
  (doseq [failure [:launch :running]]
    (fixture/with-root
      (fn [root]
        (let [answer! (fn [command answer]
                        (cond
                          (and (= :launch failure) (:exec/stdin command)) (anomaly/anomaly :fault "fixture launch failed" {})
                          (and (= :running failure) (str/includes? (last (:exec/argv command)) "if live; then"))
                          (assoc answer :exec/stdout "running")
                          :else answer))
              {:keys [options commands receipts]} (fixture/runtime root answer!)
              called (atom 0)
              instance (hosted/environment-runner
                        (assoc options :load-workflow identity
                               :run-placed! (fn [& _] (swap! called inc) :completed)))]
          (try
            (is (= :failed (deref (fixture/submit instance (random-uuid) {} (constantly true)) fixture/deref-wait-ms :timeout)))
            (is (= (if (= :launch failure) 0 1) @called))
            (is (= 1 (count (filter :exec/stdin @commands))))
            (is (some #(= :environment/release (:receipt/operation %)) @receipts))
            (is (some #(true? (get-in % [:ledger/entry :ai.miniforge.worker-model.workload-credential/revoked]))
                      (fixture/ledger-entries root)))
            (finally (runner/shutdown! instance))))))))

(deftest ^{:stratum 0} test-unfinished-run-has-a-durable-cleanup-handoff
  (fixture/with-root
    (fn [root]
      (let [{:keys [options provider pin]} (fixture/runtime root)
            authority (model/hosted-authority (fixture/authority-options options))
            started (promise)
            gate (promise)
            settings (java.io.StringReader. "{:concurrency 1 :capacity 2 :shutdown-wait-ms 25}")
            instance (hosted/environment-runner
                      (assoc options :load-workflow identity
                             :run-placed! (fn [_ _ _ placement]
                                            (deliver started (:session placement))
                                            @gate :completed))
                      settings)
            id (random-uuid)]
        (try
          (let [done (fixture/submit instance id {} (constantly true))
                session (deref started fixture/deref-wait-ms nil)]
            (is session)
            (is (= #{id} (:job-runner/unfinished (runner/shutdown! instance))))
            (let [[handoff] ((:pending-placements authority))]
              (is (= (:session/binding session) (:placement/binding handoff)))
              (is (string? (:placement/credential-id handoff)))
              (let [fresh (env/create-controller {:provider provider :clock #(java.time.Instant/now)
                                                  :emit! (constantly nil) :persist! (constantly nil)
                                                  :ledger (env/file-ledger (str root "/leases"))
                                                  :model-grant-directory root :model-authority-pin pin})
                    peer (model/hosted-authority (assoc (fixture/authority-options options) :environment fresh))]
                (let [leases (io/file root "leases")
                      original (io/file root "original-leases")]
                  (is (.renameTo leases original))
                  (is (.mkdir leases))
                  (doseq [file (.listFiles original) :when (.isFile file)]
                    (io/copy file (io/file leases (.getName file))))
                  (try
                    (is (not (hosted/recover-placement! fresh peer handoff)))
                    (is (= [(:placement/id handoff)] (mapv :placement/id ((:pending-placements peer)))))
                    (finally
                      (doseq [file (reverse (file-seq leases))] (io/delete-file file))
                      (is (.renameTo original leases)))))
                (let [pinned (env/pin-lease-controller fresh ((:lease-store-pin! peer)))]
                  (is (= (:placement/lease handoff) (env/placement-lease pinned (:placement/acting handoff) (:placement/request handoff)))))
                (is (hosted/recover-placement! fresh peer handoff))))
            (deliver gate true)
            (is (= :failed (deref done fixture/deref-wait-ms :timeout)))
            (is (empty? ((:pending-placements authority)))))
          (finally (deliver gate true) (runner/shutdown! instance)))))))

(deftest ^{:stratum 0} test-a-readiness-wait-out-of-range-is-an-invalid-option
  (fixture/with-root
    (fn [root]
      (let [{:keys [options]} (fixture/runtime root)]
        (doseq [wait [0 60001 "30000" nil]]
          (is (= :anomalies.job-runner-environment/invalid-options
                 (anomaly/subtype (hosted/environment-runner (assoc options :load-workflow identity
                                                                    :run-placed! (constantly :completed)
                                                                    :readiness-wait-ms wait))))
              (pr-str wait)))))))

(deftest ^{:stratum 0} test-hosted-runner-requires-durable-lease-history
  (fixture/with-root
    (fn [root]
      (let [{:keys [options]} (fixture/runtime root)
            memory-options (-> options
                               (assoc-in [:environment :controller/ledger] (env/memory-ledger))
                               (assoc :load-workflow identity :run-placed! (constantly :completed)))]
        (is (anomaly/anomaly? (hosted/environment-runner memory-options)))))))

(deftest ^{:stratum 0} test-journal-backed-runner-verifies-and-uses-the-lease-store
  (fixture/with-root
    (fn [root]
      (let [{:keys [options]} (fixture/runtime root)
            options (-> options
                        (assoc-in [:environment :controller/ledger] (env/journal-ledger (str root "/journal-leases")))
                        (assoc :load-workflow identity :run-placed! (constantly :completed)))
            instance (hosted/environment-runner options)]
        (try
          (is (true? (runner/write-ready? instance)))
          (is (= :completed (deref (fixture/submit instance (random-uuid) {} (constantly true)) fixture/deref-wait-ms :timeout)))
          (finally (runner/shutdown! instance)))))))

(deftest ^{:stratum 0} test-storage-replacement-after-claim-cannot-provision-a-workload
  (fixture/with-root
    (fn [root]
      (let [{:keys [options commands provider]} (fixture/runtime root)
            leases (io/file root "leases")
            retained (io/file root "retained-leases")
            moved? (atom false)
            options (assoc options :load-workflow identity :run-placed! (constantly :completed)
                           :placement! (fn [_ run-id _ resources]
                                         (reset! moved? (.renameTo leases retained))
                                         (fixture/plan root run-id resources)))
            instance (hosted/environment-runner options)]
        (try
          (is (= :failed (deref (fixture/submit instance (random-uuid) {} (constantly true)) fixture/deref-wait-ms :timeout)))
          (is @moved?)
          (is (empty? @commands))
          (is (empty? @(:state provider)))
          (is (not (.exists leases)))
          (finally
            (when (.exists retained) (.renameTo retained leases))
            (runner/shutdown! instance)))))))

(deftest ^{:stratum 0} test-lease-ledger-write-outage-closes-hosted-readiness
  (fixture/with-root
    (fn [root]
      (let [{:keys [options]} (fixture/runtime root)
            options (assoc options :load-workflow identity :run-placed! (constantly :completed))
            instance (hosted/environment-runner options)
            leases (io/file root "leases")
            retained (io/file root "retained-leases")]
        (try
          (is (true? (runner/write-ready? instance)))
          (is (.renameTo leases retained))
          (is (false? (runner/write-ready? instance)))
          (is (anomaly/anomaly? (hosted/environment-runner options)))
          (is (not (.exists leases)))
          (spit leases "unavailable lease directory")
          (is (false? (runner/write-ready? instance)))
          (is (anomaly/anomaly? (hosted/environment-runner options)))
          (is (.delete leases))
          (is (.renameTo retained leases))
          (is (true? (runner/write-ready? instance)))
          (finally (runner/shutdown! instance)))))))

(deftest ^{:stratum 0} test-root-authority-and-spend-outages-close-readiness
  (fixture/with-root
    (fn [root]
      (let [{:keys [options]} (fixture/runtime root)
            options (assoc options :load-workflow identity :run-placed! (constantly :completed))
            instance (hosted/environment-runner options)
            controls (io/file root "grants" "model-controls")
            effects (io/file root "grants" "model-effects")
            retained (io/file root "retained-effects")
            publish! durability/publish-bytes!]
        (try
          (is (true? (runner/write-ready? instance)))
          (with-redefs [durability/publish-bytes! (fn [tmp bytes place!]
                                                    (if (= controls (.getParentFile (io/file tmp)))
                                                      (anomaly/anomaly :fault "fixture root write outage" {})
                                                      (publish! tmp bytes place!)))]
            (is (false? (runner/write-ready? instance)))
            (is (anomaly/anomaly? (hosted/environment-runner options))))
          (is (true? (runner/write-ready? instance)))
          (is (.renameTo effects retained))
          (is (false? (runner/write-ready? instance)))
          (is (anomaly/anomaly? (hosted/environment-runner options)))
          (is (not (.exists effects)))
          (is (.renameTo retained effects))
          (is (true? (runner/write-ready? instance)))
          (finally
            (when (.exists retained) (.renameTo retained effects))
            (runner/shutdown! instance)))))))

(deftest ^{:stratum 0} test-unreadable-root-anchor-blocks-cached-placement-authority
  (fixture/with-root
    (fn [root]
      (let [{:keys [options]} (fixture/runtime root)
            options (assoc options :load-workflow identity :run-placed! (constantly :completed))
            instance (hosted/environment-runner options)
            authority (model/hosted-authority (fixture/authority-options options))
            controls (io/file root "grants" "model-controls")
            file (some #(when (and (.isFile %) (str/ends-with? (.getName %) ".edn")
                                   (str/includes? (slurp %) ":ledger/key [:worker-model/placement-partition]")) %)
                       (file-seq controls))
            contents (slurp file)
            {:keys [acting request attempt config spend-grant]} (fixture/plan root (random-uuid) {})]
        (try
          (is (true? ((:placement-ready? authority))))
          (spit file "{")
          (is (false? (runner/write-ready? instance)))
          (is (anomaly/anomaly? (hosted/environment-runner options)))
          (is (anomaly/anomaly? ((:begin-placement! authority) acting request attempt config (:grant/id spend-grant))))
          (spit file contents)
          (is (true? (runner/write-ready? instance)))
          (finally (spit file contents) (runner/shutdown! instance)))))))

(deftest ^{:stratum 0} test-first-startup-can-retry-an-interrupted-marker-publication
  (fixture/with-root
    (fn [root]
      (let [{:keys [options]} (fixture/runtime root)
            options (assoc options :load-workflow identity :run-placed! (constantly :completed))
            controls (io/file root "grants" "model-controls")
            marker (io/file controls "placements" ".placement-generation")
            stranded (io/file controls ".placement-marker-stranded.tmp")
            write! durability/write-new-text!]
        (with-redefs [durability/write-new-text! (fn [file text]
                                                   (if (str/starts-with? (.getName file) ".placement-marker-")
                                                     (do (spit file "incomplete")
                                                         (anomaly/anomaly :fault "fixture interrupted marker write" {}))
                                                     (write! file text)))]
          (is (anomaly/anomaly? (hosted/environment-runner options))))
        (is (not (.exists marker)))
        (spit stranded "interrupted staging data")
        (let [instance (hosted/environment-runner options)]
          (try
            (is (true? (runner/write-ready? instance)))
            (is (re-matches #"[0-9a-f-]{36}" (slurp marker)))
            (finally (runner/shutdown! instance))))))))

(deftest ^{:stratum 0} test-missing-placement-partition-closes-write-readiness
  (fixture/with-root
    (fn [root]
      (let [{:keys [options]} (fixture/runtime root)
            options (assoc options :load-workflow identity :run-placed! (constantly :completed))
            instance (hosted/environment-runner options)
            partition (io/file root "grants" "model-controls" "placements")
            retained (io/file root "retained-placement")
            marker (io/file partition ".placement-generation")
            saved-marker (io/file root "retained-placement-marker")]
        (try
          (is (true? (runner/write-ready? instance)))
          (is (.renameTo partition retained))
          (is (false? (runner/write-ready? instance)))
          (is (anomaly/anomaly? (hosted/environment-runner options)))
          (is (.renameTo retained partition))
          (is (true? (runner/write-ready? instance)))
          (is (.renameTo marker saved-marker))
          (is (false? (runner/write-ready? instance)))
          (is (anomaly/anomaly? (hosted/environment-runner options)))
          (spit marker (str (random-uuid)))
          (is (false? (runner/write-ready? instance)))
          (is (anomaly/anomaly? (hosted/environment-runner options)))
          (is (.delete marker))
          (is (.renameTo saved-marker marker))
          (is (true? (runner/write-ready? instance)))
          (finally (runner/shutdown! instance)))))))

(deftest ^{:stratum 0} test-preflight-refusal-settles-intent-without-reserving
  (fixture/with-root
    (fn [root]
      (let [{:keys [options receipts]} (fixture/runtime root)
            provider (env/fake-provider {:fake/probe-failures [:fixture/unsupported]})
            options (assoc-in options [:environment :controller/provider] provider)
            authority (model/hosted-authority (fixture/authority-options options))
            instance (hosted/environment-runner
                      (assoc options :load-workflow identity :run-placed! (constantly :completed)))]
        (try
          (is (= :failed (deref (fixture/submit instance (random-uuid) {} (constantly true)) fixture/deref-wait-ms :timeout)))
          (is (= [[:environment/acquire :anomalies.agent-environment/preflight-failed]]
                 (mapv (juxt :receipt/operation :receipt/reason) @receipts)))
          (is (empty? ((:pending-placements authority))))
          (finally (runner/shutdown! instance)))))))

(deftest ^{:stratum 0} test-placement-intent-is-durable-before-acquisition
  (fixture/with-root
    (fn [root]
      (let [{:keys [options]} (fixture/runtime root)
            authority (model/hosted-authority (fixture/authority-options options))
            observed (atom nil)
            id (random-uuid)
            instance (hosted/environment-runner
                      (assoc options :load-workflow identity :run-placed! (constantly :completed)))]
        (try
          (with-redefs [env/acquire! (fn [_ _ _ request]
                                       (reset! observed [request ((:pending-placements authority))])
                                       (anomaly/anomaly :fault "fixture lost acquisition reply" {}))]
            (is (= :failed (deref (fixture/submit instance id {} (constantly true)) fixture/deref-wait-ms :timeout))))
          (let [[request [intent]] @observed]
            (is (= id (:environment/run-id request)))
            (is (= request (:placement/request intent)))
            (is (nil? (:placement/lease intent))))
          (finally (runner/shutdown! instance)))))))

(deftest ^{:stratum 0} test-environment-runner-conforms
  (fixture/with-root
    (fn [root]
      (let [settings "{:concurrency 2 :capacity 4 :shutdown-wait-ms 100}"
            build (fn [{:keys [workflows observe!]}]
                    (let [dir (str root "/" (random-uuid))
                          {:keys [options]} (fixture/runtime dir)
                          configured (assoc options
                                            :load-workflow (fn [{:keys [id]}] (when-not (= :unknown (get workflows id)) (get workflows id)))
                                            :run-placed! (fn [workflow id inputs _]
                                                           (observe! id inputs)
                                                           (case workflow
                                                             :completes :completed
                                                             :fails :failed
                                                             :cancels :cancelled
                                                             :throws (throw (ex-info "fixture workflow fault" {}))
                                                             (do @(:blocks workflow) :completed))))]
                      ;; Conformance exercises an admitted runner. A cold file
                      ;; store may need another bounded readiness probe first.
                      (loop [remaining 3]
                        (let [instance (hosted/environment-runner configured (java.io.StringReader. settings))]
                          (if (and (> remaining 1) (= :anomalies.job-runner-environment/authority-unavailable (anomaly/subtype instance)))
                            (recur (dec remaining))
                            instance)))))
            results (runner/check-adapter {:build build :concurrency 2 :capacity 4})]
        (is (= 14 (count results)))
        (doseq [{:check/keys [id passed? expected actual]} results]
          (is passed? (pr-str {:id id :expected expected :actual actual})))))))

(comment (test-environment-runner-conforms))
