;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.environment-notifications-test
  (:require [ai.miniforge.dag-executor.interface :as dag]
            [ai.miniforge.event-stream.interface :as events]
            [ai.miniforge.gate.interface :as gate]
            [ai.miniforge.logging.interface :as log]
            [ai.miniforge.workflow.boundary.environment :as boundary]
            [ai.miniforge.workflow.environment-notifications :as notifications]
            [ai.miniforge.workflow.environment-test-fixtures :as env-fixtures]
            [ai.miniforge.workflow.messages :as messages]
            [ai.miniforge.workflow.runner-environment :as environment]
            [ai.miniforge.workflow.runner-preparation :as preparation]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} capture! [sink entry] (swap! sink conj entry))

(def ^{:stratum 0} ^:private egress-log-events
  #{:workflow/capsule-open-egress :workflow/capsule-egress-unconfirmed})

(defn- ^{:stratum 0} fail! [failure & _] (throw failure))

(defn- ^{:stratum 0} verify-interruption! [failure operation]
  (try+
    (let [caught (try+ (operation) (catch Object _ (:throwable &throw-context)))
          flagged? (.isInterrupted (Thread/currentThread))]
      (is (identical? failure caught))
      (is flagged?))
    (finally (Thread/interrupted))))

(defn- ^{:stratum 0} context [mode]
  {:execution/mode mode
   :execution/id (random-uuid)
   :execution/executor :fixture
   :execution/environment-id (random-uuid)
   :execution/worktree-path "/fixture/worktree"})

(defn- ^{:stratum 0} persisted [reference]
  (dag/ok {:persisted? true :bundle-path reference :branch "fixture-branch"}))

(defn- ^{:stratum 0} acquire-reporting-egress
  "dag/acquire-environment! for an executor that reports `open?` as its
   capsule's :egress/open? (nil: reports none)."
  [open? executor _task-id _config]
  (dag/ok {:environment-id (name executor) :workdir (name executor)
           :metadata (if (some? open?) {:egress/open? open?} {})}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} capturing-logger [sink]
  (log/create-logger {:min-level :debug :output (partial capture! sink)}))

(defn- ^{:stratum 1} acquisition-notices
  "Acquire a `mode` environment whose executor reports `open?` as its
   egress, the runtime stubbed. Returns the run id and the open-egress log
   entries and events of that one acquisition."
  [mode open?]
  (let [sink (atom []) published (atom []) run-id (random-uuid)]
    (with-redefs [environment/env-logger (log/create-logger {:min-level :debug :output (partial capture! sink)})
                  dag/create-executor-registry identity
                  dag/select-executor (fn [registry & _] (if (contains? registry :worktree) :worktree :capsule))
                  dag/executor-type identity
                  dag/acquire-environment! (partial acquire-reporting-egress open?)
                  boundary/head-sha (constantly nil)
                  events/publish! (fn [_stream event] (swap! published conj event))]
      (environment/acquire-execution-environment! :fixture-workflow
                                                  {:execution-mode mode
                                                   :event-stream (events/create-event-stream)
                                                   :run-id run-id}))
    {:run-id run-id
     :logs (filterv (comp egress-log-events :log/event) @sink)
     :events (filterv #(= :capsule/open-egress (:event/type %)) @published)}))

(defn- ^{:stratum 1} pre-acquired-notices
  "Prepare a `mode` run whose capsule its caller acquired before it, as
   `mf run --sandbox` does, with `metadata` as the capsule's
   :environment-metadata (nil: none). Returns the run id, the environment
   preparation acquired (nil: none), and the egress log entries and events."
  [mode metadata]
  (let [sink (atom []) published (atom []) run-id (random-uuid)]
    (with-redefs [environment/env-logger (log/create-logger {:min-level :debug :output (partial capture! sink)})
                  events/publish! (fn [_stream event] (swap! published conj event))]
      (let [opts (cond-> {:execution-mode mode :executor (env-fixtures/task-executor :docker) :environment-id "capsule"
                          :event-stream (events/create-event-stream) :workflow-id run-id}
                   metadata (assoc :environment-metadata metadata))]
        {:run-id run-id
         :acquired (first (preparation/acquire-environment {:workflow/id :fixture-workflow} {} opts))
         :logs (filterv (comp egress-log-events :log/event) @sink)
         :events (filterv #(= :capsule/open-egress (:event/type %)) @published)}))))

(deftest ^{:stratum 1} public-persistence-preserves-publication-interruption
  (let [failure (InterruptedException. "fixture publication interruption")]
    (with-redefs [dag/persist-workspace! (constantly (persisted "fixture.bundle"))
                  events/workspace-persisted (constantly {})
                  events/publish! (partial fail! failure)]
      (verify-interruption! failure
                            (partial environment/persist-workspace-at-phase-boundary!
                                     (assoc (context :local) :event-stream :fixture)
                                     {:execution/current-phase :plan})))))

(deftest ^{:stratum 1} local-acquisition-cannot-swallow-interruption
  (let [failure (InterruptedException. "fixture acquisition interruption")]
    (with-redefs [environment/dag-executor-fns (partial fail! failure)]
      (verify-interruption! failure
                            (partial environment/acquire-execution-environment! (random-uuid) {})))))

(deftest ^{:stratum 1} local-restoration-cannot-swallow-interruption
  (let [failure (InterruptedException. "fixture restore interruption")
        options {:resume-workspace {:bundle-path "fixture.bundle" :branch "fixture"}}]
    (with-redefs [dag/create-executor-registry (constantly :registry)
                  dag/select-executor (constantly :executor)
                  dag/restore-workspace! (partial fail! failure)
                  dag/acquire-environment! (constantly nil)]
      (verify-interruption! failure
                            (partial environment/acquire-execution-environment! (random-uuid) options)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} public-persistence-renders-catalog-text-and-retains-tier
  (doseq [[mode tier] [[:local :worktree] [:governed :remote] [nil :worktree]]]
    (let [sink (atom []) reference "fixture.bundle"
          logger (capturing-logger sink)]
      (with-redefs [environment/env-logger logger
                    ;; The fixture worktree is not a repo; this test is about
                    ;; the persisted notice, so the secret scan reads clean.
                    gate/outgoing-secrets (constantly {:passed? true})
                    dag/persist-workspace! (constantly (persisted reference))]
        (environment/persist-workspace-at-phase-boundary! (context mode) {:execution/current-phase :plan}))
      (let [entry (first @sink)
            message (:log/message entry)]
        (is (= :workflow/workspace-persisted (:log/event entry)))
        (is (= tier (get-in entry [:data :persist-tier])))
        (is (= (messages/system :env/persisted {:reference reference}) message))
        (is (str/includes? message reference))))))

(deftest ^{:stratum 2} governed-open-egress-warns-once-naming-the-capsule
  ;; N11-delta-2 EG.41 / TO 43. The executor reports open egress for no
  ;; profile, :standard and :full (oci-cli-security-gate-test).
  (let [{:keys [run-id logs events]} (acquisition-notices :governed true)
        entry (first logs)]
    (is (= 1 (count logs)))
    (is (= :warn (:log/level entry)))
    (is (= (messages/t :env/open-egress {:capsule "capsule"}) (:log/message entry)))
    (is (str/includes? (:log/message entry) "capsule"))
    (is (= [[:capsule/open-egress "capsule" run-id :open]]
           (mapv (juxt :event/type :capsule/id :workflow/id :egress/status) events)))))

(deftest ^{:stratum 2} governed-unreported-egress-warns-it-is-unconfirmed
  ;; An executor that records no egress, such as the Kubernetes one, cannot
  ;; say its capsule's egress is closed.
  (let [{:keys [run-id logs events]} (acquisition-notices :governed nil)]
    (is (= [[:workflow/capsule-egress-unconfirmed (messages/t :env/egress-unconfirmed {:capsule "capsule"})]]
           (mapv (juxt :log/event :log/message) logs)))
    (is (= [[:capsule/open-egress "capsule" run-id :unconfirmed]]
           (mapv (juxt :event/type :capsule/id :workflow/id :egress/status) events)))))

(deftest ^{:stratum 2} closed-egress-and-local-runs-do-not-warn
  ;; :restricted and :none report closed egress (oci-cli-security-gate-test).
  (doseq [[mode open?] [[:governed false] [:local true] [:local nil]]]
    (let [{:keys [logs events]} (acquisition-notices mode open?)]
      (is (= [] logs) (str mode " " open?))
      (is (= [] events) (str mode " " open?)))))

(deftest ^{:stratum 2} an-interrupted-egress-warning-releases-the-capsule-and-its-worktree
  ;; The runner installs its own cleanup only after acquisition returns.
  (let [failure (InterruptedException. "fixture egress warning interruption")
        released (atom #{})]
    (with-redefs [environment/env-logger (capturing-logger (atom []))
                  dag/create-executor-registry identity
                  dag/select-executor (fn [registry & _] (if (contains? registry :worktree) :worktree :capsule))
                  dag/executor-type identity
                  dag/acquire-environment! (partial acquire-reporting-egress true)
                  dag/release-environment! (fn [executor env-id] (swap! released conj [executor env-id]) (dag/ok {}))
                  boundary/head-sha (constantly nil)
                  events/publish! (partial fail! failure)]
      (verify-interruption! failure
                            #(environment/acquire-execution-environment!
                              :fixture-workflow {:execution-mode :governed
                                                 :event-stream (events/create-event-stream)
                                                 :run-id (random-uuid)})))
    (is (= #{[:capsule "capsule"] [:worktree "worktree"]} @released))))

(deftest ^{:stratum 2} no-environment-does-not-warn
  (let [sink (atom [])]
    (notifications/warn-open-egress! (capturing-logger sink) nil (random-uuid) nil)
    (is (= [] @sink))))

(deftest ^{:stratum 2} a-pre-acquired-governed-capsule-warns-by-its-metadata
  ;; `mf run --sandbox` acquires its capsule before the run, so the run's
  ;; own acquisition, which warns, never runs.
  (doseq [[metadata log-event message status] [[{:egress/open? true} :workflow/capsule-open-egress
                                                 :env/open-egress :open]
                                                [nil :workflow/capsule-egress-unconfirmed
                                                 :env/egress-unconfirmed :unconfirmed]]]
    (let [{:keys [run-id acquired logs events]} (pre-acquired-notices :governed metadata)]
      (is (nil? acquired) "nothing more is acquired")
      (is (= [[log-event (messages/t message {:capsule "capsule"})]] (mapv (juxt :log/event :log/message) logs))
          (pr-str metadata))
      (is (= [[:capsule/open-egress "capsule" run-id status]]
             (mapv (juxt :event/type :capsule/id :workflow/id :egress/status) events))
          (pr-str metadata)))))

(deftest ^{:stratum 2} a-pre-acquired-capsule-with-closed-egress-or-a-local-run-does-not-warn
  (doseq [[mode metadata] [[:governed {:egress/open? false}] [:local {:egress/open? true}] [:local nil]]]
    (let [{:keys [logs events]} (pre-acquired-notices mode metadata)]
      (is (= [] logs) (str mode " " (pr-str metadata)))
      (is (= [] events) (str mode " " (pr-str metadata))))))

(comment ::packaged-persistence-diagnostics)
