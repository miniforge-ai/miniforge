;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester (christopher@miniforge.ai)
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
(ns ai.miniforge.job-service.lifecycle-integration-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.interface :as caller]
   [ai.miniforge.job-runner.interface :as runner]
   [ai.miniforge.job-service-http.admission-recovery :as recovery]
   [ai.miniforge.job-service-http.composition :as composition]
   [ai.miniforge.job-service-http.diagnostics :as diagnostics]
   [ai.miniforge.job-service-http.listener :as listener]
   [ai.miniforge.job-service.http-fixture :as fixture]
   [ai.miniforge.job-service.interface :as service]
   [ai.miniforge.job-store.interface :as store]
   [ai.miniforge.ledger-store.interface :as ledger]
   [clojure.test :refer [deftest is]])
  (:import [java.io StringReader]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} wait-ms 5000)

(def ^{:stratum 0} owner
  (let [principal (some (fn [{:member/keys [principal]}]
                          (when (= "alice" (:principal/display-name principal)) (:principal/id principal)))
                        (vals (:directory/members caller/conformance-scenario)))]
    {:material/caller-id "app-a" :material/principal-id principal}))

(defn- ^{:stratum 0} ports [ownership-ready? execution-log run-workflow! overrides]
  (let [authority (caller/reference-adapter caller/conformance-scenario)
        storage (ledger/memory-ledger)]
    (merge {:ledger storage
            :recovery {:interval-ms 60000 :page-size 16 :shutdown-wait-ms 5000
                       :read-page! (constantly {:candidates [] :next-cursor nil}) :authorize! (constantly false)}
            :runner-settings (StringReader. "{:concurrency 1 :capacity 2 :shutdown-wait-ms 5000}")
            :service-ports {:authenticator authority :authorizer authority :workflows [fixture/workflow]
                            :store-write-ready? (constantly true) :ownership-ready? ownership-ready?
                            :execution-log execution-log}
            :runner-ports {:load-workflow identity :run-workflow! run-workflow!}}
           overrides)))

(defn- ^{:stratum 0} capture-listener [service stopping]
  (fn [svc _]
    (deliver service svc)
    {:stop! (fn [] (deliver stopping true) true)}))

(deftest ^{:stratum 0} test-shutdown-diagnostics-report-incomplete-work
  (let [healthy {:listener/stopped? true :recovery/stopped? true :runner/shutdown {:job-runner/unfinished #{}}}
        unfinished (-> healthy
                       (assoc :recovery/stopped? false)
                       (assoc-in [:runner/shutdown :job-runner/unfinished] #{(random-uuid)}))
        runner-error (assoc healthy :runner/shutdown (anomaly/sub-anomaly :fault :fixture/drain "Fixture drain" {}))
        output (fn [answer]
                 (with-out-str (binding [*err* *out*] (diagnostics/report-shutdown! answer))))]
    (is (= "" (output healthy)))
    (is (re-find #"recovery stopped: false, unfinished workflows: 1" (output unfinished)))
    (is (re-find #"runner failure: :fixture/drain" (output runner-error)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} submit [svc key]
  (get-in (service/submit! svc owner key (fixture/submit-body key)) [:job-service/job :run-id]))

(defn- ^{:stratum 1} wait-ignoring-interruption [release]
  (loop []
    (when (try (deref release wait-ms true) false (catch InterruptedException _ true))
      (recur))))

(deftest ^{:stratum 1} test-deployment-fence-can-refuse-a-durable-write
  (let [captured (promise)
        stopped-listener (promise)
        allowed? (atom true)
        worker-calls (atom [])
        write! (fn [commit! refused] (if @allowed? (commit!) refused))
        opts (-> (ports (constantly true) (constantly nil)
                        (fn [_ id _] (swap! worker-calls conj id) :completed) {})
                 (assoc-in [:service-ports :write-fence!] write!))]
    (with-redefs [listener/start! (capture-listener captured stopped-listener)]
      (let [running (composition/start! opts)
            svc (deref captured wait-ms nil)
            stop! (:stop! running)]
        (try
          (reset! allowed? false)
          (let [answer (service/submit! svc owner "authority-fence" (fixture/submit-body "blocked"))]
            (is (= :not-write-ready (get-in answer [:anomaly/data :job-service/error]))))
          (is (empty? @worker-calls))
          (is (true? (:recovery/stopped? (stop!))))
          (finally (when stop! (stop!))))))))

(deftest ^{:stratum 1} test-recovery-feeds-controls-to-the-trusted-supervisor
  (let [captured (promise)
        stopped-listener (promise)
        report (promise)
        ready? (atom false)
        pages (atom 0)
        run-id (random-uuid)
        control-id (random-uuid)
        candidate {:scope ["tenant-a" "owner-a"] :run-id run-id :control-id control-id}
        callback (fn [svc scope run-id control-id]
                   [(identical? svc (deref captured 0 nil)) scope run-id control-id])
        recovery {:interval-ms 10 :page-size 1 :shutdown-wait-ms 5000
                  :read-page! (fn [_ _]
                                {:candidates (if (= 1 (swap! pages inc))
                                               [candidate candidate] [candidate])
                                 :next-cursor nil})
                  :authorize! (constantly false)
                  :reconcile-control! callback
                  :report! #(deliver report [% @pages])}]
    (with-redefs [listener/start! (capture-listener captured stopped-listener)]
      (let [running (composition/start! (ports #(deref ready?) (constantly nil) (constantly :completed)
                                               {:recovery recovery}))
            stop! (:stop! running)]
        (try
          (is (some? (deref captured wait-ms nil)))
          (is (zero? @pages))
          (reset! ready? true)
          (is (= [{:recovery/run-id run-id :recovery/control-id control-id
                   :recovery/result [true (:scope candidate) run-id control-id]}
                  2] (deref report wait-ms nil)))
          (finally (when stop! (stop!))))))))

(deftest ^{:stratum 1} test-control-recovery-respects-the-composed-write-fence
  (let [captured (promise)
        stopped-listener (promise)
        report (promise)
        called (atom false)
        cursors (atom [])
        reread (promise)
        recovery {:interval-ms 10 :page-size 1 :shutdown-wait-ms wait-ms
                  :read-page! (fn [cursor _]
                                (when (= 2 (count (swap! cursors conj cursor)))
                                  (deliver reread @cursors))
                                {:candidates [{:scope ["tenant-a" "owner-a"]
                                               :run-id (random-uuid) :control-id (random-uuid)}]
                                 :next-cursor "next"})
                  :authorize! (constantly false)
                  :reconcile-control! (fn [& _] (reset! called true))
                  :report! #(deliver report %)}
        opts (-> (ports (constantly true) (constantly nil) (constantly :completed) {:recovery recovery})
                 (assoc-in [:service-ports :write-fence!] (fn [_ refused] refused))
                 (assoc :runner-factory (fn [settings]
                                          (runner/in-process-runner {:load-workflow identity :run-workflow! (constantly :completed)
                                                                     :write-ready? (constantly false)} settings))))]
    (with-redefs [listener/start! (capture-listener captured stopped-listener)]
      (let [{:keys [stop!]} (composition/start! opts)]
        (try
          (is (= {:readiness/write? false} (service/readiness (deref captured wait-ms nil))))
          (is (= :not-write-ready (get-in (deref report wait-ms nil)
                                          [:recovery/result :anomaly/data :job-service/error])))
          (is (= [nil nil] (deref reread wait-ms nil)))
          (is (false? @called))
          (finally (when stop! (stop!))))))))

(deftest ^{:stratum 1} test-recovery-pauses-between-candidates-without-advancing
  (let [captured (promise)
        stopped-listener (promise)
        readiness-lost (promise)
        advanced (promise)
        ready? (atom true)
        calls (atom [])
        cursors (atom [])
        scope ["tenant-a" "owner-a"]
        run-id (random-uuid)
        control-ids [(random-uuid) (random-uuid)]
        candidates (mapv #(hash-map :scope scope :run-id run-id :control-id %) control-ids)
        ownership? (fn []
                     (let [answer @ready?]
                       (when-not answer (deliver readiness-lost true))
                       answer))
        recovery {:interval-ms 10 :page-size 2 :shutdown-wait-ms wait-ms
                  :read-page! (fn [cursor _]
                                (swap! cursors conj cursor)
                                (when cursor (deliver advanced [cursor @calls]))
                                {:candidates (if cursor [] candidates) :next-cursor "next"})
                  :authorize! (constantly false)
                  :reconcile-control! (fn [_ _ _ id]
                                        (when (= 1 (count (swap! calls conj id)))
                                          (reset! ready? false))
                                        :reconciled)}
        opts (ports ownership? (constantly nil) (constantly :completed) {:recovery recovery})]
    (with-redefs [listener/start! (capture-listener captured stopped-listener)]
      (let [{:keys [stop!]} (composition/start! opts)
            [first-id second-id] control-ids]
        (try
          (is (true? (deref readiness-lost wait-ms false)))
          (is (= [first-id] @calls))
          (is (= [nil] @cursors))
          (reset! ready? true)
          (is (= ["next" [first-id first-id second-id]] (deref advanced wait-ms nil)))
          (is (= [nil nil "next"] (take 3 @cursors)))
          (finally (when stop! (stop!))))))))

(deftest ^{:stratum 1} test-interrupted-readiness-does-not-start-control-recovery
  (let [captured (promise)
        stopped-listener (promise)
        probing (promise)
        release (promise)
        probes (atom 0)
        calls (atom 0)
        ownership? (fn []
                     (when (= 2 (swap! probes inc))
                       (deliver probing true)
                       (try (deref release wait-ms nil)
                            (catch InterruptedException _ (.interrupt (Thread/currentThread)))))
                     true)
        recovery {:interval-ms 10 :page-size 1 :shutdown-wait-ms wait-ms
                  :read-page! (constantly {:candidates [{:scope ["tenant-a" "owner-a"]
                                                         :run-id (random-uuid) :control-id (random-uuid)}]
                                           :next-cursor nil})
                  :authorize! (constantly false)
                  :reconcile-control! (fn [& _] (swap! calls inc))}
        opts (ports ownership? (constantly nil) (constantly :completed) {:recovery recovery})]
    (with-redefs [listener/start! (capture-listener captured stopped-listener)]
      (let [{:keys [stop!]} (composition/start! opts)]
        (try
          (is (true? (deref probing wait-ms false)))
          (is (true? (:recovery/stopped? (stop!))))
          (is (zero? @calls))
          (finally
            (deliver release true)
            (when stop! (stop!))))))))

(deftest ^{:stratum 1} test-shutdown-during-a-fence-preflight-refuses-control-dispatch
  (let [captured (promise)
        stopped-listener (promise)
        preflight (promise)
        release (promise)
        report (promise)
        calls (atom 0)
        deployment-fence (fn [commit! _]
                           (let [answer (commit!)]
                             (deliver preflight answer)
                             (try (deref release wait-ms nil)
                                  (catch InterruptedException _ (.interrupt (Thread/currentThread))))
                             answer))
        recovery {:interval-ms 10 :page-size 1 :shutdown-wait-ms wait-ms
                  :read-page! (constantly {:candidates [{:scope ["tenant-a" "owner-a"]
                                                         :run-id (random-uuid) :control-id (random-uuid)}]
                                           :next-cursor "next"})
                  :authorize! (constantly false)
                  :reconcile-control! (fn [& _] (swap! calls inc))
                  :report! #(deliver report %)}
        opts (-> (ports (constantly true) (constantly nil) (constantly :completed) {:recovery recovery})
                 (assoc-in [:service-ports :write-fence!] deployment-fence))]
    (with-redefs [listener/start! (capture-listener captured stopped-listener)]
      (let [{:keys [stop!]} (composition/start! opts)]
        (try
          (is (true? (deref preflight wait-ms false)))
          (is (true? (:recovery/stopped? (stop!))))
          (is (= :not-write-ready (get-in (deref report wait-ms nil)
                                          [:recovery/result :anomaly/data :job-service/error])))
          (is (zero? @calls))
          (finally
            (deliver release true)
            (when stop! (stop!))))))))

(deftest ^{:stratum 1} test-failed-listener-start-shuts-down-the-runner-once
  (let [refusal (anomaly/sub-anomaly :fault :anomalies.job-service-http/fixture "Fixture refusal" {})
        thrown (ex-info "Fixture startup exception" {})
        shutdown! runner/shutdown!]
    (doseq [[start-listener expected] [[(constantly refusal) refusal] [(fn [& _] (throw thrown)) thrown]]]
      (let [stops (atom 0)]
        (with-redefs [listener/start! start-listener
                      runner/shutdown! (fn [instance] (swap! stops inc) (shutdown! instance))]
          (let [result (try
                         (composition/start! (ports (constantly true) (constantly nil) (constantly :completed) {}))
                         (catch Exception cause cause))]
            (is (identical? expected result))
            (is (= 1 @stops))))))))

(deftest ^{:stratum 1} test-recovery-start-failure-rolls-back-listener-and-admission
  (let [captured (promise)
        stopped-listener (promise)
        startup (ex-info "Fixture scheduler startup failed" {})
        commit (promise)
        opts (ports (constantly true) (constantly nil) (constantly :completed) {})]
    (with-redefs [listener/start! (capture-listener captured stopped-listener)
                  recovery/start! (fn [svc _]
                                    (deliver commit ((:write-fence! svc) (constantly :committed) :closed))
                                    (throw startup))]
      (is (identical? startup (try (composition/start! opts) (catch Exception cause cause))))
      (is (= :closed (deref commit 0 nil)))
      (is (true? (deref stopped-listener wait-ms false)))
      (let [svc (deref captured 0 nil)]
        (is (some? svc))
        (is (false? (:readiness/write? (service/readiness svc))))))))

(deftest ^{:stratum 1} test-recovery-rejects-malformed-and-oversized-pages-without-advancing
  (let [captured (promise)
        stopped-listener (promise)
        ready (promise)
        run-id (random-uuid)
        scope ["tenant-a" "owner-a"]
        candidate {:scope scope :run-id run-id}
        requests (atom [])
        recovered (atom [])
        authorized (atom [])
        report (promise)
        pages [{:candidates [candidate candidate] :next-cursor "wrong-size"}
               {:candidates [(assoc candidate :run-id "bad-id")] :next-cursor "wrong-id"}
               {:candidates [candidate] :next-cursor "valid"}]
        recovery {:interval-ms 10 :page-size 1 :shutdown-wait-ms wait-ms
                  :read-page! (fn [cursor size]
                                (let [n (dec (count (swap! requests conj [cursor size])))]
                                  (get pages n {:candidates [] :next-cursor nil})))
                  :authorize! (fn [id] (swap! authorized conj id) true)
                  :report! #(deliver report %)}]
    (with-redefs [listener/start! (capture-listener captured stopped-listener)
                  service/recover-admitted-run! (fn [_ addressed-scope addressed-id authorize!]
                                                  (swap! recovered conj [addressed-scope addressed-id])
                                                  (authorize! addressed-id))]
      (let [{:keys [stop!]} (composition/start!
                             (ports #(realized? ready) (constantly nil) (constantly :completed) {:recovery recovery}))]
        (try
          (deliver ready true)
          (is (true? (deref report wait-ms false)))
          (is (= [[nil 1] [nil 1] [nil 1]] (take 3 @requests)))
          (is (= [[scope run-id]] @recovered))
          (is (= [run-id] @authorized))
          (finally (when stop! (stop!))))))))

(deftest ^{:stratum 1} test-recovery-keeps-advancing-when-the-reporter-fails
  (let [captured (promise)
        stopped-listener (promise)
        progress (promise)
        visited (atom [])
        scope ["tenant-a" "owner-a"]
        [first-id second-id :as run-ids] [(random-uuid) (random-uuid)]
        page (mapv #(hash-map :scope scope :run-id %) run-ids)
        recovery {:interval-ms 10 :page-size 2 :shutdown-wait-ms wait-ms
                  :read-page! (fn [cursor _]
                                (when cursor (deliver progress [cursor @visited]))
                                {:candidates (if cursor [] page) :next-cursor "next"})
                  :authorize! (constantly false)
                  :report! #(when (= first-id %) (throw (ex-info "Fixture failed to report" {})))}
        opts (ports (constantly true) (constantly nil) (constantly :completed) {:recovery recovery})]
    (with-redefs [listener/start! (capture-listener captured stopped-listener)
                  service/recover-admitted-run! (fn [_ _ id _] (swap! visited conj id) id)]
      (let [{:keys [stop!]} (composition/start! opts)]
        (try
          (is (= ["next" [first-id second-id]] (deref progress wait-ms nil)))
          (finally (when stop! (stop!))))))))

(deftest ^{:stratum 1} test-recovery-dispatches-controls-while-runner-is-unavailable
  (let [captured (promise)
        stopped (promise)
        called (promise)
        control-id (random-uuid)
        recovery {:interval-ms 10 :page-size 1 :shutdown-wait-ms 1000
                  :read-page! (constantly {:candidates [{:scope ["tenant-a" "owner-a"]
                                                         :run-id (random-uuid) :control-id control-id}]
                                           :next-cursor nil})
                  :authorize! (constantly false)
                  :reconcile-control! (fn [_ _ _ id] (deliver called id) :verified)}
        factory (fn [settings] (runner/in-process-runner {:load-workflow identity :run-workflow! (constantly :completed)
                                                          :write-ready? (constantly false)} settings))]
    (with-redefs [listener/start! (capture-listener captured stopped)]
      (let [running (composition/start! (ports (constantly true) (constantly nil) (constantly :completed)
                                               {:recovery recovery :runner-factory factory}))]
        (try
          (is (= {:readiness/write? false} (service/readiness (deref captured wait-ms nil))))
          (is (= control-id (deref called wait-ms nil)))
          (finally ((:stop! running))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-compose-an-opt-in-runner
  (let [captured (promise)
        stopped-listener (promise)
        ran (promise)
        factory-calls (atom 0)
        factory (fn [settings]
                  (swap! factory-calls inc)
                  (runner/in-process-runner {:load-workflow identity
                                             :run-workflow! (fn [_ id _] (deliver ran id) :completed)}
                                            settings))
        options (ports (constantly true) (constantly nil)
                       (fn [& _] (throw (AssertionError. "default runner selected")))
                       {:runner-factory factory})]
    (with-redefs [listener/start! (capture-listener captured stopped-listener)]
      (let [{:keys [stop!]} (composition/start! options)]
        (try
          (let [id (submit (deref captured wait-ms nil) "opt-in")]
            (is (= id (deref ran wait-ms nil)))
            (is (= 1 @factory-calls)))
          (finally (stop!)))))))

(deftest ^{:stratum 2} test-shutdown-fences-a-claim-with-a-pending-readiness-probe
  (let [captured (promise)
        entering-claim (promise)
        stopped-listener (promise)
        release (promise)
        first-probe? (atom true)
        performed (atom [])
        ready? (fn []
                 (if (compare-and-set! first-probe? true false)
                   true
                   (do (deliver entering-claim true) (deref release wait-ms false))))
        run! (fn [_ id _] (swap! performed conj id) :completed)]
    (with-redefs [listener/start! (capture-listener captured stopped-listener)]
      (let [running (composition/start! (ports ready? (constantly nil) run! {}))
            svc (deref captured wait-ms nil)
            stop! (:stop! running)]
        (try
          (let [id (submit svc "shutdown")]
            (is (uuid? id))
            (is (true? (deref entering-claim wait-ms false)))
            (let [stop-result (future (stop!))]
              (is (true? (deref stopped-listener wait-ms false)))
              (deliver release true)
              (is (true? (:listener/stopped? (deref stop-result wait-ms nil)))))
            (is (empty? @performed))
            (is (= :admitted (get-in (service/inspect svc owner id) [:execution :state]))))
          (finally
            (deliver release true)
            (when stop! (stop!))))))))

(deftest ^{:stratum 2} test-recovery-retries-an-admission-left-behind-by-readiness
  (let [captured (promise)
        stopped-listener (promise)
        first-started (promise)
        release (promise)
        claim-refused (promise)
        recovered (promise)
        ready? (atom true)
        candidate-page (atom [])
        permitted (atom nil)
        ran (atom [])
        run! (fn [_ id {:strs [task]}]
               (swap! ran conj id)
               (if (= task "first")
                 (do (deliver first-started true) (deref release wait-ms false))
                 (deliver recovered id))
               :completed)
        logged (fn [failure]
                 (when (= :claim (:execution/stage failure))
                   (deliver claim-refused failure)))
        requested-page (promise)
        recovery {:interval-ms 15 :page-size 1 :shutdown-wait-ms 5000
                  :read-page! (fn [cursor size]
                                (if (nil? cursor)
                                  {:candidates [] :next-cursor "owned"}
                                  (do
                                    (deliver requested-page [cursor size])
                                    {:candidates @candidate-page :next-cursor nil})))
                  :authorize! #(= @permitted (:recovery/run-id %))}
        options (ports #(deref ready?) logged run! {:recovery recovery})]
    (with-redefs [listener/start! (capture-listener captured stopped-listener)]
      (let [running (composition/start! options)
            svc (deref captured wait-ms nil)
            stop! (:stop! running)]
        (try
          (let [first-id (submit svc "first")]
            (is (true? (deref first-started wait-ms false)))
            (let [id (submit svc "second")
                  scope (:job-store/scope (store/read-run (:store svc) id))]
              (is (uuid? id))
              (reset! permitted id)
              (reset! candidate-page [{:scope scope :run-id id}])
              (reset! ready? false)
              (deliver release true)
              (is (= id (:execution/run-id (deref claim-refused wait-ms nil))))
              (is (= :admitted (get-in (service/inspect svc owner id) [:execution :state])))
              (reset! ready? true)
              (is (= id (deref recovered wait-ms nil)))
              (is (= ["owned" 1] (deref requested-page wait-ms nil)))
              (is (= [first-id id] @ran))))
          (finally
            (deliver release true)
            (when stop! (stop!))))))))

(deftest ^{:stratum 2} test-shutdown-reports-an-unfinished-recovery-callback
  (let [captured (promise)
        stopped-listener (promise)
        entered (promise)
        release (promise)
        exited (promise)
        recovery {:interval-ms 10 :page-size 1 :shutdown-wait-ms 25
                  :read-page! (fn [_ _]
                                (deliver entered true)
                                (wait-ignoring-interruption release)
                                (deliver exited true)
                                {:candidates [] :next-cursor nil})
                  :authorize! (constantly false)}]
    (with-redefs [listener/start! (capture-listener captured stopped-listener)]
      (let [running (composition/start! (ports (constantly true) (constantly nil) (constantly :completed)
                                               {:recovery recovery}))
            stop! (:stop! running)]
        (try
          (is (true? (deref entered wait-ms false)))
          (let [stopped (stop!)]
            (is (false? (:recovery/stopped? stopped)))
            (is (true? (:listener/stopped? stopped))))
          (finally
            (deliver release true)
            (is (true? (deref exited wait-ms false)))
            (when stop! (stop!))))))))

(deftest ^{:stratum 2} test-shutdown-returns-while-a-fenced-control-is-in-flight
  (let [captured (promise)
        stopped-listener (promise)
        entered (promise)
        release (promise)
        after-shutdown (promise)
        callback (fn [svc _ _ _]
                   (let [fence (:write-fence! svc)]
                     (fence #(do (deliver entered true) (wait-ignoring-interruption release)) :closed)
                     (deliver after-shutdown (fence (constantly :wrote) :closed))))
        recovery {:interval-ms 10 :page-size 1 :shutdown-wait-ms 25
                  :read-page! (constantly {:candidates [{:scope ["tenant-a" "owner-a"]
                                                         :run-id (random-uuid) :control-id (random-uuid)}]
                                           :next-cursor nil})
                  :authorize! (constantly false) :reconcile-control! callback}
        opts (ports (constantly true) (constantly nil) (constantly :completed) {:recovery recovery})]
    (with-redefs [listener/start! (capture-listener captured stopped-listener)]
      (let [{:keys [stop!]} (composition/start! opts)]
        (try
          (is (true? (deref entered wait-ms false)))
          (let [stopping (future (stop!))
                answer (deref stopping wait-ms {})]
            (is (true? (:listener/stopped? answer)))
            (is (false? (:recovery/stopped? answer))))
          (deliver release true)
          (is (= :closed (deref after-shutdown wait-ms nil)))
          (finally
            (deliver release true)
            (when stop! (stop!))))))))

(deftest ^{:stratum 2} test-supervisor-retries-running-candidates-without-claiming-a-new-attempt
  (let [captured (promise)
        stopped-listener (promise)
        candidate (atom nil)
        entered (promise)
        recovered (promise)
        attempts (atom [])
        recovery {:interval-ms 10 :page-size 1 :shutdown-wait-ms wait-ms
                  :read-page! (fn [_ _] {:candidates (if-let [row @candidate] [row] []) :next-cursor nil})
                  :authorize! (constantly true)}
        opts (-> (ports (constantly true) (constantly nil)
                        (fn [_ id _] (deliver entered id) :pending) {:recovery recovery})
                 (assoc-in [:runner-ports :recover-workflow!]
                           (fn [_ id inputs _ attempt]
                             (let [seen (swap! attempts conj [id inputs attempt])]
                               (if (= 1 (count seen)) :pending
                                   (do (deliver recovered true) :completed))))))
        storage (store/ledger-backed-store (:ledger opts))]
    (with-redefs [listener/start! (capture-listener captured stopped-listener)]
      (let [running (composition/start! opts)
            stop! (:stop! running)
            svc (deref captured wait-ms nil)]
        (try
          (let [id (submit svc "running-recovery")]
            (is (= id (deref entered wait-ms nil)))
            (reset! candidate {:scope (:job-store/scope (store/read-run storage id)) :run-id id :running? true})
            (is (true? (deref recovered wait-ms false)))
            (is (empty? (get-in (stop!) [:runner/shutdown :job-runner/unfinished])))
            (is (= [[id {"task" "running-recovery"} 1] [id {"task" "running-recovery"} 1]] @attempts))
            (is (= :completed (get-in (store/read-run storage id) [:job-store/run :run/dimensions :execution :state])))
            (is (= 1 (get-in (store/read-run storage id) [:job-store/run :run/attempt]))))
          (finally (when stop! (stop!))))))))

(comment
  (test-shutdown-fences-a-claim-with-a-pending-readiness-probe))
