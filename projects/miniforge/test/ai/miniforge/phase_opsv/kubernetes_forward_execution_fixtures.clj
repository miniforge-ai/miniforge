;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-forward-execution-fixtures
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.evidence-bundle.interface :as evidence]
            [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.event-stream.interface :as events]
            [ai.miniforge.execution-grant.opsv-scope-fixtures :as clock]
            [ai.miniforge.execution-grant.run-authority-fixtures :as authority]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-http :as http]
            [ai.miniforge.phase-opsv.boundary.kubernetes-forward-dispatch :as dispatch]
            [ai.miniforge.phase-opsv.interface :as phase]
            [babashka.fs :as fs]
            [clojure.test :refer [is]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} stop-record! [{:keys [host/record]}]
  (let [request (authority/stop-request (:workflow-run/id @record))]
    (reset! record (assoc (authority/stopped request)
                          :workflow/identity-digest authority/identity-digest
                          :authority/fenced-attempt (:authority/attempt @record)))))

(defn ^{:stratum 0} dispositions [{:keys [ctx]}]
  (filterv #(= :opsv.actuation/disposition (:event/type %)) (events/get-events (:event-stream ctx))))

(defn ^{:stratum 0} assembly [{:keys [ctx]}]
  (evidence/get-opsv-assembly (:opsv/evidence-assembly-store ctx)
                              (get-in ctx [:execution/input :opsv/evidence-bundle-id])))

(defn ^{:stratum 0} current [{:keys [host/runtime]}]
  ((:current-context runtime)))

(defn ^{:stratum 0} disabled [fixture]
  ((:host/update-context! fixture) update :execution/opts dissoc :opsv/experiment-execution)
  fixture)

(defn ^{:stratum 0} deny-policy! [fixture]
  ((:host/update-context! fixture) assoc-in
                                   [:execution/opts :opsv/governance :policy/context :opsv/allowed-environments] #{}))

(defn ^{:stratum 0} capture-issuance! [captured issue! directory request now]
  (swap! captured conj request)
  (issue! directory request now))

(defn ^{:stratum 0} on-claim! [change! armed {:keys [host/runtime request] :as fixture} _calls _options]
  (let [record (effect/read-record (:effects-directory runtime) (:effect/id request))]
    (when (and (= :committing (:effect/state record)) (compare-and-set! armed true false))
      (change! fixture))))

(defn- ^{:stratum 0} context [{:keys [ctx input]}]
  (-> ctx
      (assoc :execution/status :running)
      (assoc-in [:execution/opts :opsv/experiment-execution]
                {:experiment/enabled? true :environment/class :staging :experiment/environment "staging"
                 :experiment/declaration (get-in input [:load :declaration])})))

(defn- ^{:stratum 0} host-runtime [directory authority-directory registered time current]
  (let [effects-directory (str (fs/path directory "native-forward-effects"))
        breach-directory (str (fs/path directory "native-forward-breaches"))
        read-clock (partial deref time)
        read-context (:current-context current)]
    (merge registered {:effects-directory effects-directory
                       :authority-directory authority-directory
                       :breach-directory breach-directory
                       :clock read-clock
                       :current-context read-context})))

(defn- ^{:stratum 0} guarded-read! [record root id _budget stopped? prepare!]
  (is (identical? authority/root root))
  (is (= id (str (:workflow-run/id @record))))
  (anomaly/let-ok [start! (prepare! (authority/observed @record))]
    (if @stopped? (authority/io-failure) (start!))))

(defn ^{:stratum 0} track-dispatch! [returned? dispatch! & args]
  (let [result (apply dispatch! args)]
    (reset! returned? true)
    result))

(defn- ^{:stratum 0} observe-after-stop! [returned? stop! observe! & args]
  (is @returned?)
  (is (false? (:effects-settled? (stop!))))
  (apply observe! args))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} execute-during-stop! [execute {:keys [host/supervisor host/clock] :as fixture}]
  (let [returned? (atom false)
        stop! #(phase/stop-supervised-runs! supervisor @clock)]
    (with-redefs [dispatch/dispatch! (partial track-dispatch! returned? dispatch/dispatch!)
                  http/observe! (partial observe-after-stop! returned? stop! http/observe!)]
      (let [execution (execute fixture)]
        (is (true? (:effects-settled? (stop!))))
        execution))))

(defn ^{:stratum 1} registered-runtime [root owner f {:keys [directory] :as fixture}]
  (let [current (phase/create-experiment-context (context fixture))
        time (atom clock/now)
        supervisor (phase/create-run-supervisor)
        authority-directory (str (fs/path directory "native-forward-authority"))
        registered (phase/register-attempt-control! supervisor root owner authority-directory (constantly true))
        runtime (host-runtime directory authority-directory registered time current)]
    (is (some? (:control registered)))
    (f (assoc fixture :host/runtime runtime :host/update-context! (:update-context! current)
              :host/clock time :host/supervisor supervisor))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} with-runtime [f {:keys [ctx] :as fixture}]
  (let [id (:execution/id ctx)
        attempt {:workflow/attempt-id (random-uuid) :authority/fence-generation 1}
        owner (assoc attempt :workflow/id id :workflow/identity-digest authority/identity-digest)
        record (atom (assoc (authority/active id) :workflow/identity-digest authority/identity-digest
                            :authority/attempt attempt))]
    (with-redefs [durability/with-current-record! (partial guarded-read! record)]
      (registered-runtime authority/root owner f (assoc fixture :host/record record)))))

(comment
  (fn? with-runtime))
