;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-load-creation-execution-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.content-hash.interface :as hash]
            [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.execution-grant.opsv-scope-fixtures :as clock]
            [ai.miniforge.opsv-actuation.interface :as actuation]
            [ai.miniforge.phase-opsv.boundary.http-transport :as transport]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-audit :as audit]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-http :as http]
            [ai.miniforge.phase-opsv.boundary.kubernetes-forward-dispatch :as dispatch]
            [ai.miniforge.phase-opsv.interface :as phase]
            [ai.miniforge.phase-opsv.kubernetes-forward-execution-fixtures :as forward]
            [ai.miniforge.phase-opsv.kubernetes-handoff-workers :as worker]
            [ai.miniforge.phase-opsv.kubernetes-load-creation-execution-fixtures :as fixtures]
            [ai.miniforge.phase-opsv.kubernetes-load-provider-fixtures :as native]
            [ai.miniforge.phase-opsv.kubernetes-load-request :as proposal]
            [ai.miniforge.phase-opsv.kubernetes-inventory-fixtures :as inventory]
            [ai.miniforge.phase-opsv.kubernetes-verification-fixtures :as target]
            [ai.miniforge.phase-opsv.prometheus-test-support :as wire]
            [cheshire.core :as json]
            [babashka.fs :as fs]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [try+]])
  (:import [java.util.concurrent CompletableFuture]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} check-refused [transform reads? fixture]
  (let [[result calls] (fixtures/execute (transform fixture))]
    (is (anomaly/anomaly? result))
    (is (= reads? (boolean (seq calls))))
    (is (empty? (fixtures/posts calls)))
    (is (empty? (fs/glob (str (get-in fixture [:host/runtime :authority-directory]) "/grants") "*.grant.edn")))
    (is (empty? (forward/dispositions fixture)))))

(defn- ^{:stratum 0} substitute-next-intent [prepare change next? ctx input baseline]
  (let [intent (prepare ctx input baseline)]
    (if (compare-and-set! next? true false) (change intent) intent)))

(defn- ^{:stratum 0} check-replay [fixture]
  (let [[first-result _] (fixtures/execute fixture)
        [result calls] (fixtures/execute fixture)]
    (is (= :succeeded (:effect/state first-result)))
    (is (= :conflict (:anomaly/type result)))
    (is (= first-result (get-in result [:anomaly/data :effect/transaction])))
    (is (empty? calls))))

(defn- ^{:stratum 0} ok-response [fixture]
  (let [body (json/generate-string (native/native-response fixture))]
    (wire/completed (wire/response body {:status transport/success-status}))))

(defn- ^{:stratum 0} check-unknown [response {:keys [host/runtime] :as fixture}]
  (let [[result calls] (fixtures/execute-response fixture (response fixture) (constantly nil))
        record (get-in result [:anomaly/data :effect/transaction])]
    (is (= :unknown-outcome (:effect/state record)))
    (is (= record (effect/read-record (:effects-directory runtime) (:effect/id record))))
    (is (= 1 (count (fixtures/posts calls))))
    (is (true? (:stopped? (actuation/mutation-status (:fence runtime)))))
    (is (some? (:grant/revoked-at (grant/current (:authority-directory runtime) (:effect/grant-id record)))))))

(defn- ^{:stratum 0} check-success [{:keys [host/runtime] :as fixture}]
  (let [[result calls] (fixtures/execute fixture)
        request (first (fixtures/posts calls))
        audit (forward/dispositions fixture)
        assembly (forward/assembly fixture)]
    (is (= :succeeded (:effect/state result)))
    (is (= :granted (:effect/authority result)))
    (is (= result (effect/read-record (:effects-directory runtime) (:effect/id result))))
    (is (= (get-in fixture [:input :load :limits :effect/id]) (:effect/id result)))
    (is (= native/created-uid (get-in result [:effect/observed :kubernetes/resource :uid])))
    (is (= 1 (count (fixtures/posts calls))))
    (is (= :post (:method (last calls))))
    (is (= fixtures/claimed-target-read-count (count (butlast calls))))
    (is (every? #(= :get (:method %)) (butlast calls)))
    (is (= (get-in result [:effect/proposal :kubernetes/request :body]) (json/parse-string (:body request))))
    (is (= 1 (count (get-in (json/parse-string (:body request)) ["spec" "schedulingGates"]))))
    (is (= [:proposed :committing :succeeded] (mapv :opsv/effect-state audit)))
    (is (every? (:opsv/event-refs assembly) (map :event/id audit)))
    (is (contains? (:opsv/grant-refs assembly) (:effect/grant-id result)))
    (is (not-any? #(contains? (:effect/observed result) %) [:load/started? :slo/passed? :recovery/verified?]))))

(defn- ^{:stratum 0} change-after-claim! [change fixture calls _options]
  (when (= fixtures/claimed-target-read-count (count calls))
    (case change
      :policy (forward/deny-policy! fixture)
      :stop (phase/stop-supervised-runs! (:host/supervisor fixture) clock/now)
      :expiry (reset! (:host/clock fixture) (.plusSeconds clock/now fixtures/beyond-grant-lifetime-seconds))
      :revoke (fixtures/revoke-current-grant! fixture))))

(defn- ^{:stratum 0} arm-constructor-fault! [next? _fixture calls _options]
  (when (= fixtures/initial-root-read-count (count calls)) (reset! next? true)))

(defn- ^{:stratum 0} track-dispatch! [returned? dispatch! & args]
  (let [result (apply dispatch! args)]
    (reset! returned? true)
    result))

(defn- ^{:stratum 0} signal-observation! [returned? observing observe! & args]
  (deliver observing @returned?)
  (apply observe! args))

(defn- ^{:stratum 0} stop-before-success! [stop! record! ctx directory effect-id decision]
  (when (= :succeeded (:effect/state (effect/read-record directory effect-id)))
    (stop!))
  (record! ctx directory effect-id decision))

(defn- ^{:stratum 0} check-settled! [stop! creating]
  (let [[result calls] (deref creating worker/timeout-ms nil)]
    (is (= :succeeded (:effect/state result)))
    (is (= native/created-uid (get-in result [:effect/observed :kubernetes/resource :uid])))
    (is (= 1 (count (fixtures/posts calls))))
    (is (true? (:effects-settled? (stop!))))))

(defn- ^{:stratum 0} stop-before-reply! [stop! ^CompletableFuture pending reply]
  (let [finished (promise)
        stopping (future (worker/run-until-finished! finished stop!))]
    (try+
      (let [report (deref stopping worker/timeout-ms ::timeout)]
        (is (true? (:cleanup-confirmed? report)))
        (is (false? (:effects-settled? report)))
        (is (not (.isDone pending))))
      (finally
        (.complete pending reply)
        (worker/join! finished stopping)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-final-audit! [{:keys [host/supervisor] :as fixture}]
  (let [report (promise)
        stop! (partial phase/stop-supervised-runs! supervisor clock/now)]
    (with-redefs [audit/record! (partial stop-before-success! #(deliver report (stop!)) audit/record!)]
      (let [[result calls] (fixtures/execute fixture)]
        (is (= :succeeded (:effect/state result)))
        (is (= 1 (count (fixtures/posts calls))))
        (is (false? (:effects-settled? (deref report 0 nil))))
        (is (true? (:effects-settled? (stop!))))))))

(defn- ^{:stratum 1} check-handoff [{:keys [host/supervisor] :as fixture}]
  (let [returned? (atom false)
        observing (promise)
        finished (promise)
        pending (CompletableFuture.)
        reply @(native/response fixture)
        stop! (partial phase/stop-supervised-runs! supervisor clock/now)
        ;; The pending POST must outlive the stop worker's entire wait.
        timed (assoc-in fixture [:request :creation/provider :kubernetes/timeout-ms] (* 2 worker/timeout-ms))
        create! (partial fixtures/execute-response timed pending (constantly nil))]
    (with-redefs [dispatch/dispatch! (partial track-dispatch! returned? dispatch/dispatch!)
                  http/observe! (partial signal-observation! returned? observing http/observe!)]
      (let [creating (future (worker/run-until-finished! finished create!))]
        (try+
          (when (is (true? (deref observing worker/timeout-ms false)))
            (stop-before-reply! stop! pending reply)
            (check-settled! stop! creating))
          (finally
            (.cancel pending true)
            (worker/join! finished creating)))))))

(deftest ^{:stratum 1} disabled-unretained-foreign-and-serialized-authority-inputs-refuse-before-native-reads-test
  (doseq [transform [fixtures/disabled
                     #(assoc-in % [:request :recovery/artifact-ref] (random-uuid))
                     #(assoc-in % [:request :creation/provider :kubernetes/context] "foreign-context")
                     #(assoc-in % [:request :approved?] true)
                     #(update-in % [:request :recovery/input :load :runtime :load/cpu-millis] inc)]]
    (fixtures/with-creatable (partial check-refused transform false))))

(deftest ^{:stratum 1} foreign-physical-cluster-refuses-before-authority-and-creation-test
  (doseq [path [target/cluster-path inventory/namespace-path]]
    (fixtures/with-creatable (partial check-refused #(assoc-in % [:host/routes path "metadata" "uid"] "foreign-target") true))))

(deftest ^{:stratum 1} replay-requires-reconciliation-without-another-creation-test
  (fixtures/with-creatable check-replay))

(deftest ^{:stratum 1} uncertain-creation-is-durable-fenced-and-revoked-without-retry-test
  (fixtures/with-creatable (partial check-unknown (fn [_] (wire/failed-future (java.io.IOException.))))))

(deftest ^{:stratum 1} valid-pod-without-created-status-is-not-a-creation-receipt
  (fixtures/with-creatable (partial check-unknown ok-response)))

(deftest ^{:stratum 1} created-pod-without-scheduling-gate-is-not-an-inert-creation-receipt
  (let [ungated #(native/response-for (update (native/native-response %) "spec" dissoc "schedulingGates"))]
    (fixtures/with-creatable (partial check-unknown ungated))))

(defn- ^{:stratum 1} check-substituted-intent [change fixture]
  (let [prepare proposal/prepare execute fixtures/execute next? (atom false)
        on-read! (partial arm-constructor-fault! next?)]
    (with-redefs [proposal/prepare (partial substitute-next-intent prepare change next?)
                  fixtures/execute #(execute % on-read!)]
      (check-refused identity true fixture))))

(defn- ^{:stratum 1} check-late-refusal [change {:keys [host/runtime] :as fixture}]
  (let [[result calls] (fixtures/execute fixture (partial change-after-claim! change))]
    (is (anomaly/anomaly? result))
    (is (= :failed (get-in result [:anomaly/data :effect/transaction :effect/state])))
    (is (empty? (fixtures/posts calls)))
    (is (true? (:stopped? (actuation/mutation-status (:fence runtime)))))))

(deftest ^{:stratum 1} exact-inert-creation-has-current-governance-scoped-authority-and-three-durable-audit-dispositions-test
  (fixtures/with-creatable check-success))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} creation-remains-active-until-the-success-audit-finishes
  (fixtures/with-creatable check-final-audit!))

(deftest ^{:stratum 2} inert-creation-observes-outside-admission-and-counts-until-settlement
  (fixtures/with-creatable check-handoff))

(deftest ^{:stratum 2} substituted-constructor-identity-or-payload-refuses-before-any-authority-or-disposition-test
  (doseq [change [#(assoc % :effect/id (random-uuid))
                  #(assoc-in % [:opsv/experiment :opsv/payload-hash] (hash/content-hash {:unplanned true}))]]
    (fixtures/with-creatable (partial check-substituted-intent change))))

(deftest ^{:stratum 2} changed-policy-stop-revocation-and-expiry-after-claim-refuse-before-the-first-native-post-test
  (doseq [change [:policy :stop :revoke :expiry]] (fixtures/with-creatable (partial check-late-refusal change))))

(comment
  (fixtures/with-creatable check-success))
