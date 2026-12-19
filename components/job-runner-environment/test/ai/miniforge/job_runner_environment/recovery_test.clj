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
(ns ai.miniforge.job-runner-environment.recovery-test
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-worker.interface :as worker]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.file-durability.interface :as durability]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.job-runner-environment.placement :as placement]
   [ai.miniforge.job-runner-environment.fixture :as fixture]
   [ai.miniforge.job-runner-environment.interface :as hosted]
   [ai.miniforge.worker-model.interface :as model]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is]])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} thread-id "12345678-1234-4123-8123-123456789abc")

(def ^{:stratum 0} turn-dir "/work/.miniforge/worker/1-1")

(defn- ^{:stratum 0} authority-for [options]
  (model/hosted-authority (select-keys options [:environment :generate! :credential-ttl-seconds])))

(defn- ^{:stratum 0} launches [commands]
  (filterv :exec/stdin @commands))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} attach! [root options]
  (let [authority (authority-for options)
        {:keys [acting request attempt config spend-grant provision-grant] :as plan} (fixture/plan root (random-uuid) {})
        _ (is (some true? (repeatedly 3 (:placement-ready? authority))))
        {:placement/keys [id request]} ((:begin-placement! authority) acting request attempt config (:grant/id spend-grant))
        lease (:environment/lease (env/acquire! (:environment options) acting provision-grant request))
        binding (worker/bind acting lease spend-grant config attempt)]
    (is (:ledger/revision ((:record-placement-lease! authority) id lease binding)))
    (is (:ledger/revision ((:record-launch! authority) binding fixture/profile (:gateway-url options))))
    {:authority authority :plan plan :handoff (some #(when (= id (:placement/id %)) %) ((:pending-placements authority)))}))

(defn- ^{:stratum 1} write-native-session! [environment acting lease]
  (env/write-file! environment acting lease (str turn-dir "/out.jsonl")
                   (str "{\"type\":\"thread.started\",\"thread_id\":\"" thread-id "\"}\n"
                        "{\"type\":\"turn.completed\",\"usage\":{\"input_tokens\":30,\"output_tokens\":40}}\n")))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-fresh-supervisor-reconciles-and-renews-before-continuation
  (fixture/with-root
    (fn [root]
      (let [{:keys [options commands environment]} (fixture/runtime root)
            now (atom (Instant/now))
            options (assoc options :environment (assoc environment :controller/clock #(deref now))
                           :load-workflow identity :run-placed! (constantly :completed))
            {:keys [authority plan handoff]} (attach! root options)
            {:keys [acting spend-grant]} plan
            {:placement/keys [id lease binding]} handoff
            started (hosted/resume-placement! options plan handoff)
            first-token (str/trim (:exec/stdin (first (launches commands))))
            digest (:placement/credential-id (first ((:pending-placements authority))))]
        (is (= 1 (:session/turn (:session started))))
        (is (= 1 (count (launches commands))))
        (is (= :anomalies.agent-worker/native-session-unknown
               (anomaly/subtype (worker/send-input! (:worker-controller started) acting spend-grant (:session started) "No session yet"))))
        (is (= :state/completed (:status/state (worker/inspect (:worker-controller started) acting (:session started)))))
        (is (true? ((:with-worker-record! authority) id binding
                    (fn [record persist!]
                      (persist! (assoc record :record/turn-starting? true
                                       :record/uncertain-turn {:turn/number 2 :turn/text-digest (hash/content-hash "Finish the fixture")}))))))
        (is (= :anomalies.agent-worker/native-session-unknown
               (anomaly/subtype (worker/send-input! (:worker-controller started) acting spend-grant (:session started) "Finish the fixture"))))
        (is (= :anomalies.agent-worker/turn-uncertain
               (anomaly/subtype (worker/inspect (:worker-controller started) acting (:session started)))))
        (write-native-session! (:environment options) acting lease)
        (let [peer-options (update options :environment assoc :controller/ledger (env/file-ledger (str root "/leases"))
                                   :controller/id (random-uuid))
              peer (authority-for peer-options)
              recovered (hosted/resume-placement! peer-options plan (first ((:pending-placements peer))))
              initial (:session recovered)
              wc (:worker-controller recovered)
              input "fixture context"
              effect-id (fixture/approve! root authority acting binding input)]
          (is (= (:session started) initial))
          (is (= 1 (count (launches commands))))
          (is (nil? (hosted/resume-placement! options (assoc-in plan [:config :config/model] "changed") handoff)))
          (is (nil? (hosted/resume-placement! (assoc options :gateway-url "https://other.fixture.invalid/v1") plan handoff)))
          (is (nil? (hosted/resume-placement! options plan (update-in handoff [:placement/lease :lease/generation] inc))))
          (is (= {:usage/status :usage/partial :usage/input-tokens 30 :usage/output-tokens 40 :usage/cost-usd nil}
                 (worker/usage wc acting initial)))
          (swap! now #(.plusSeconds ^Instant % 30))
          (is (= digest (:credential/id ((:renew-credential! recovered) digest))))
          (swap! now #(.plusSeconds ^Instant % 35))
          (is (= effect-id (:model/effect-id ((:prepare! peer) first-token fixture/profile input))))
          (is (= :anomalies.agent-worker/turn-uncertain (anomaly/subtype (worker/inspect wc acting initial))))
          (is (= :anomalies.agent-worker/turn-uncertain (anomaly/subtype (worker/send-input! wc acting spend-grant initial "Different text"))))
          (let [next (worker/send-input! wc acting spend-grant initial "Finish the fixture")
                token (str/trim (:exec/stdin (last (launches commands))))
                updated (first ((:pending-placements peer)))]
            (is (= 2 (:session/turn next)))
            (is (= thread-id (:session/native-id next)))
            (is (= 2 (count (launches commands))))
            (is (str/includes? (last (:exec/argv (last (launches commands)))) (str "'resume' '" thread-id "' '-'")))
            (is (not= first-token token))
            (is (= #{(hash/content-hash token)} (:placement/renewal-ids updated)))
            (is (= (hash/content-hash token) (:credential/id ((:renew-credential! recovered)))))
            (let [restarted (hosted/resume-placement! peer-options plan updated)]
              (is (= next (:session restarted)))
              (is (= next (worker/send-input! (:worker-controller restarted) acting spend-grant initial "Finish the fixture")))
              (is (= 2 (count (launches commands))))
              (swap! now #(.plusSeconds ^Instant % 26))
              (is (anomaly/anomaly? ((:renew-credential! restarted) digest)))
              (is (not (anomaly/anomaly? (grant/revoke-stored! root (:grant/id spend-grant) :revocation/operator @now))))
              (is (anomaly/anomaly? ((:renew-credential! restarted) (hash/content-hash token))))
              (let [wc (:worker-controller restarted)
                    refused (worker/send-input! wc acting spend-grant next "A revoked grant cannot launch")]
                (is (= :anomalies.agent-worker/worker-preflight-failed (anomaly/subtype refused)))
                (is (not (true? (get-in refused [:anomaly/data :call/may-still-run?]))))
                (is (= :state/completed (:status/state (worker/inspect wc acting next))))
                (is (= 2 (count (launches commands)))))
              (is (not (str/includes? (pr-str (fixture/ledger-entries root)) token)))
              (let [record ((:with-worker-record! peer) id binding (fn [retained _] retained))
                    encoded (pr-str record)]
                (is (not (str/includes? encoded token)))
                (is (not (str/includes? encoded first-token)))
                (is (not (str/includes? encoded (:prompt plan))))
                (is (not (str/includes? encoded "Finish the fixture"))))
              (is (hosted/recover-placement! (:environment options) peer updated))
              (is (anomaly/anomaly? ((:renew-credential! restarted) digest)))
              (is (empty? ((:pending-placements peer))))
              (is (nil? (:model/effect-id ((:prepare! peer) token fixture/profile input)))))))))))

(deftest ^{:stratum 2} test-reconcile-launch-after-host-loss-before-session-publication
  (fixture/with-root
    (fn [root]
      (let [{:keys [options commands environment]} (fixture/runtime root)
            options (assoc options :load-workflow identity :run-placed! (constantly :completed))
            {:keys [authority plan handoff]} (attach! root options)
            {:keys [acting config prompt]} plan
            {:placement/keys [id lease binding]} handoff
            identity {:submission/binding binding :submission/config config :submission/prompt-digest (hash/content-hash prompt)}
            credential ((:issue-turn-credential! authority) id acting binding fixture/profile)]
        (is (true? ((:with-worker-record! authority) id binding
                    (fn [_ persist!] (persist! {:record/submission identity :record/result nil})))))
        (env/write-file! environment acting lease (str turn-dir "/owner") (hash/content-hash {:binding binding :text prompt}))
        (env/write-file! environment acting lease (str turn-dir "/credential-id") (:credential/id credential))
        (env/write-file! environment acting lease (str turn-dir "/launch/pid") (str fixture/pid "\n"))
        (let [peer (authority-for options)
              recovered (hosted/resume-placement! options plan (first ((:pending-placements peer))))]
          (is (= (str turn-dir "#" fixture/pid) (get-in recovered [:session :session/process-ref])))
          (is (empty? (launches commands)))
          (is (= (:credential/id credential) (get-in recovered [:session :session/credential-id])))
          (is (= (:credential/id credential) (:credential/id ((:renew-credential! recovered)))))
          (is (= (:session recovered) (:session (hosted/resume-placement! options plan handoff))))
          (is (hosted/recover-placement! environment peer handoff)))))))

(deftest ^{:stratum 2} test-worker-record-recovers-interrupted-publication
  (doseq [record-written? [false true]]
    (fixture/with-root
      (fn [root]
        (let [{:keys [options]} (fixture/runtime root)
              {:keys [authority plan handoff]} (attach! root options)
              {:placement/keys [id binding]} handoff
              record {:record/submission {:submission/binding binding :submission/config (:config plan)
                                          :submission/prompt-digest (hash/content-hash (:prompt plan))}
                      :record/result nil}
              publish! durability/publish-bytes!
              lost? (atom false)
              outage (anomaly/anomaly :unavailable "fixture publication interrupted" {})
              target (if record-written? ":publication/committed-revision" ":record/submission")
              failed (with-redefs [durability/publish-bytes!
                                   (fn [tmp bytes place!]
                                     (cond
                                       @lost? outage
                                       (str/includes? (String. ^bytes bytes "UTF-8") target)
                                       (do (reset! lost? true) outage)
                                       :else (publish! tmp bytes place!)))]
                       ((:with-worker-record! authority) id binding (fn [_ persist!] (persist! record))))
              peer (authority-for options)]
          (is @lost?)
          (is (anomaly/anomaly? failed))
          (is (true? ((:with-worker-record! peer) id binding
                      (fn [retained persist!]
                        (is (= (when record-written? record) retained))
                        (persist! record)))))
          (is (= record ((:with-worker-record! peer) id binding (fn [retained _] retained)))))))))

(deftest ^{:stratum 2} test-interrupted-credential-renewal-can-be-withdrawn
  (fixture/with-root
    (fn [root]
      (let [{:keys [options]} (fixture/runtime root)
            {:keys [authority plan handoff]} (attach! root options)
            {:placement/keys [id binding]} handoff
            acting (:acting plan)
            credential ((:issue-turn-credential! authority) id acting binding fixture/profile)
            digest (:credential/id credential)
            publish! durability/publish-bytes!
            lost? (atom false)
            outage (anomaly/anomaly :unavailable "fixture renewal interrupted" {})]
        (is (string? digest))
        (is (anomaly/anomaly?
             (with-redefs [durability/publish-bytes!
                           (fn [tmp bytes place!]
                             (cond
                               @lost? outage
                               (str/includes? (String. ^bytes bytes "UTF-8") ":credential/expires-at")
                               (do (publish! tmp bytes place!) (reset! lost? true) outage)
                               :else (publish! tmp bytes place!)))]
               ((:renew-placement-credential! authority) id acting binding fixture/profile digest))))
        (is @lost?)
        (let [peer (authority-for options)]
          (is (hosted/recover-placement! (:environment options) peer handoff))
          (is (empty? ((:pending-placements peer))))
          (is (anomaly/anomaly? ((:renew-placement-credential! peer) id acting binding fixture/profile digest))))))))

(deftest ^{:stratum 2} test-credential-withdrawal-reads-only-the-placements-own-slots
  (fixture/with-root
    (fn [root]
      (let [{:keys [options]} (fixture/runtime root)
            {:keys [authority plan handoff]} (attach! root options)
            {:placement/keys [id binding]} handoff
            acting (:acting plan)
            issue! #((:issue-turn-credential! authority) id acting binding fixture/profile)
            initial (issue!)
            publish! durability/publish-bytes!
            lost? (atom false)
            outage (anomaly/anomaly :unavailable "fixture renewal slot interrupted" {})
            failed (with-redefs [durability/publish-bytes!
                                 (fn [tmp bytes place!]
                                   (cond
                                     @lost? outage
                                     (str/includes? (String. ^bytes bytes "UTF-8") ":placement/credential-id")
                                     (do (reset! lost? true) outage)
                                     :else (publish! tmp bytes place!)))]
                     (issue!))
            renewed (issue!)
            other (attach! root options)
            other-id (get-in other [:handoff :placement/id])
            other-binding (get-in other [:handoff :placement/binding])
            worker-record {:record/submission {:submission/binding other-binding :submission/config (:config (:plan other))
                                               :submission/prompt-digest (hash/content-hash (:prompt (:plan other)))}
                           :record/result nil}]
        (is @lost?)
        (is (anomaly/anomaly? failed))
        (is (string? (:credential/id initial)))
        (is (string? (:credential/id renewed)))
        (is (true? ((:with-worker-record! (:authority other)) other-id other-binding (fn [_ persist!] (persist! worker-record)))))
        (let [directory (io/file (grant/model-control-directory {:store/directory root}) "placements")
              corrupt (some (fn [file]
                              (when (and (.isFile file) (str/ends-with? (.getName file) ".edn")
                                         (str/includes? (slurp file) ":record/submission")) file))
                            (file-seq directory))]
          (is (some? corrupt))
          (spit corrupt "fixture corrupt record")
          (is (anomaly/anomaly? ((:pending-placements authority))))
          (is (= {:placement/credential-id (:credential/id initial)
                  :placement/renewal-ids #{(:credential/id renewed)}}
                 ((:close-placement! authority) (:placement/id handoff))))
          (is (hosted/recover-placement! (:environment options) authority handoff)))))))

(deftest ^{:stratum 2} test-concurrent-supervisors-share-one-native-start
  (fixture/with-root
    (fn [root]
      (let [{:keys [options commands]} (fixture/runtime root)
            options (assoc options :load-workflow identity :run-placed! (constantly :completed))
            {:keys [authority plan handoff]} (attach! root options)
            entered (promise)
            release (promise)
            compose model/hosted-authority]
        ;; Pause after the durable worker claim and before credential issuance,
        ;; outside the underlying file-ledger publication locks.
        (with-redefs [model/hosted-authority
                      (fn [settings]
                        (let [built (compose settings)
                              issue! (:issue-turn-credential! built)]
                          (assoc built :issue-turn-credential!
                                 (fn [& args]
                                   (deliver entered true)
                                   (when (deref release 10000 false) (apply issue! args))))))]
          (let [winner (future (hosted/resume-placement! options plan handoff))]
            (try
              (is (true? (deref entered 5000 false)))
              (let [loser (future (hosted/resume-placement! options plan handoff))]
                (try
                  (is (= :anomalies.execution-grant/admission-busy
                         (anomaly/subtype (deref loser 5000 nil))))
                  (finally (future-cancel loser))))
              (is (empty? (launches commands)))
              (finally (deliver release true)))
            (let [started (deref winner 10000 nil)
                  _ (when-not (realized? winner) (future-cancel winner))
                  recovered (hosted/resume-placement! options plan handoff)]
              (is (= 1 (:session/turn (:session started))))
              (is (= (:session started) (:session recovered)))
              (is (= 1 (count (launches commands))))
              (is (hosted/recover-placement! (:environment options) authority handoff)))))))))

(deftest ^{:stratum 2} test-business-acceptance-checks-the-latest-native-turn
  (doseq [completed? [true false]]
    (fixture/with-root
      (fn [root]
        (let [{:keys [options environment]} (fixture/runtime root
                                             (fn [command answer]
                                               (let [script (last (:exec/argv command))]
                                                 (if (and (not completed?) (str/includes? script "1-2") (str/includes? script "'status'"))
                                                   (assoc answer :exec/stdout "1\n") answer))))
              admitted (atom nil)
              authority (authority-for options)
              _ (is (some true? (repeatedly 3 (:placement-ready? authority))))
              pinned (env/pin-lease-controller environment ((:lease-store-pin! authority)))
              runtime (assoc options :environment pinned :authority (authority-for (assoc options :environment pinned))
                             :placement! (fn [_ id _ resources] (reset! admitted (fixture/plan root id resources)))
                             :run-placed! (fn [_ _ _ {:keys [acting lease worker-controller session]}]
                                            (write-native-session! pinned acting lease)
                                            (is (= 2 (:session/turn (worker/send-input! worker-controller acting (:spend-grant @admitted) session "Continue"))))
                                            :completed))]
          (is (= (if completed? :completed :failed)
                 (placement/run-workflow! runtime :fixture (random-uuid) {} {})))
          (is (empty? ((:pending-placements (:authority runtime))))))))))

(deftest ^{:stratum 2} test-claimed-retry-renews-the-credential-of-the-original-process
  (fixture/with-root
    (fn [root]
      (let [attempts (atom 0)
            {:keys [options commands environment]}
            (fixture/runtime root (fn [command answer]
                                    (if (:exec/stdin command)
                                      (if (= 1 (swap! attempts inc))
                                        (anomaly/anomaly :unavailable "fixture lost launch reply" {})
                                        (assoc answer :exec/stdout (str fixture/pid " claimed\n")))
                                      answer)))
            options (assoc options :load-workflow identity :run-placed! (constantly :completed))
            {:keys [authority plan handoff]} (attach! root options)
            {:keys [acting prompt]} plan
            {:placement/keys [id lease binding]} handoff]
        (let [compose model/hosted-authority
              denied (with-redefs [model/hosted-authority
                                   (fn [settings]
                                     (assoc (compose settings) :issue-turn-credential!
                                            (constantly (anomaly/anomaly :unavailable "fixture credential issuer unavailable" {}))))]
                       (hosted/resume-placement! options plan handoff))]
          (is (= :anomalies.agent-worker/worker-preflight-failed (anomaly/subtype denied)))
          (is (true? (get-in denied [:anomaly/data :call/retryable-before-dispatch?])))
          (is (empty? (launches commands))))
        (let [lost (hosted/resume-placement! options plan handoff)]
          (is (true? (get-in lost [:anomaly/data :call/may-still-run?])))
          (is (true? (get-in ((:with-worker-record! authority) id binding (fn [record _] record))
                             [:record/result :anomaly/data :call/may-still-run?]))))
        (let [first-token (str/trim (:exec/stdin (first (launches commands))))
              first-digest (hash/content-hash first-token)]
          ;; The first command claimed the turn, but its PID was not yet
          ;; readable when recovery and a second launch checked the directory.
          (env/write-file! environment acting lease (str turn-dir "/owner") (hash/content-hash {:binding binding :text prompt}))
          (env/write-file! environment acting lease (str turn-dir "/credential-id") first-digest)
          (let [recovered (hosted/resume-placement! options plan handoff)
                second-token (str/trim (:exec/stdin (last (launches commands))))
                digest (get-in recovered [:session :session/credential-id])]
            (is (= 2 (count (launches commands))))
            (is (not= first-token second-token))
            (is (= first-digest digest))
            (is (= first-digest (:credential/id ((:renew-credential! recovered)))))
            (is (= first-digest (:credential/id ((:renew-credential! (hosted/resume-placement! options plan handoff))))))
            (is (= #{(hash/content-hash second-token)} (:placement/renewal-ids (first ((:pending-placements authority))))))
            (is (hosted/recover-placement! environment authority handoff))))))))
