;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-load-quiescence-retention-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.evidence-bundle.interface :as evidence]
            [ai.miniforge.phase-opsv.boundary.kubernetes-load-target :as target]
            [ai.miniforge.phase-opsv.kubernetes-load-quiescence-fixtures :as quiescence]
            [ai.miniforge.phase-opsv.kubernetes-load-quiescence-retention-fixtures :as fixtures]
            [ai.miniforge.phase-opsv.protected-material :as protected]
            [ai.miniforge.redaction.interface :as redaction]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [try+]])
  (:import [java.io IOException]
           [java.util.concurrent TimeoutException]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} check-retained [expected transform {:keys [pod record] :as fixture}]
  (let [observed-pod (transform pod)
        routes (fixtures/routes fixture observed-pod)
        expected-pod (redaction/redact observed-pod)
        [result calls] (fixtures/retain fixture routes)
        report (:opsv/native-load-quiescence result)
        value (fixtures/check-lineage fixture result)]
    (is (not (anomaly/anomaly? result)))
    (is (= expected (get-in report [:load/observation :load/quiescence])))
    (is (= expected-pod (get-in report [:load/observation :load/pod])))
    (is (= (:effect/id record) (get-in report [:load/observation :load/creation-record :effect/id])))
    (is (every? #(= :get (:method %)) calls))
    (is (not-any? #(contains? report %) [:verification/passed? :load/absent? :recovery/verified?]))
    value))

(defn- ^{:stratum 0} check-denied [fixture]
  (let [changed (assoc-in fixture [:ctx :execution/opts :opsv/recovery-plan-admission
                                   :recovery/approved-plan-hashes] #{})
        [result calls] (fixtures/retain changed (fixtures/routes fixture (:pod fixture)))]
    (is (anomaly/anomaly? result))
    (is (empty? calls))
    (is (empty? (:opsv/phase-produced-artifact-refs result)))))

(defn- ^{:stratum 0} check-closed-input [fixture]
  (let [changed (assoc-in fixture [:request :approved?] true)
        [result calls] (fixtures/retain changed (fixtures/routes fixture (:pod fixture)))]
    (is (anomaly/anomaly? result))
    (is (empty? calls))
    (is (empty? (:opsv/phase-produced-artifact-refs result)))))

(defn- ^{:stratum 0} publication-refused! [_directory _value]
  (anomaly/anomaly :unavailable "injected artifact publication refusal" {}))

(defn- ^{:stratum 0} check-unacknowledged [{:keys [pod ctx] :as fixture}]
  (let [routes (fixtures/routes fixture (fixtures/secret-bearing pod))
        [result _] (with-redefs [evidence/accumulate-opsv-evidence! (constantly nil)]
                     (fixtures/retain fixture routes))
        {:keys [artifact/id opsv/phase-output]} (:anomaly/data result)
        directory (get-in ctx [:execution/opts :opsv/artifact-directory])
        published (when (uuid? id) (artifact/read-published directory id))]
    (is (anomaly/anomaly? result))
    (is (uuid? id))
    (is (= id (:artifact/id published)))
    (is (protected/valid? ctx published))
    (is (= (:artifact/content published) (:opsv/native-load-quiescence phase-output)))
    (is (not (str/includes? (pr-str phase-output) fixtures/secret-sentinel)))
    (is (= [] (:opsv/phase-produced-artifact-refs phase-output)))))

(defn- ^{:stratum 0} check-read-failure [{:keys [pod] :as fixture}]
  (let [routes (fixtures/routes fixture (fixtures/foreign pod))
        [result calls] (fixtures/retain fixture routes)
        observed (get-in result [:opsv/native-load-quiescence :load/observation])]
    (is (not (anomaly/anomaly? result)))
    (is (seq (:opsv/phase-produced-artifact-refs result)))
    (is (anomaly/anomaly? observed))
    (is (nil? (:load/quiescence observed)))
    (is (every? #(= :get (:method %)) calls))))

(defn- ^{:stratum 0} fail-root! [confirm! checks position failure & args]
  (if (= position (swap! checks inc))
    (throw failure)
    (apply confirm! args)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} root-failures! [fixture]
  (let [routes (fixtures/routes fixture (:pod fixture))]
    (doseq [position [1 2]
            [category fault] [[:timeout (TimeoutException. fixtures/secret-sentinel)]
                              [:unavailable (IOException. fixtures/secret-sentinel)]]]
      (let [checks (atom 0)
            confirm! (partial fail-root! target/confirm! checks position fault)
            [result calls] (with-redefs [target/confirm! confirm!] (fixtures/retain fixture routes))
            observed (get-in result [:opsv/native-load-quiescence :load/observation])]
        (is (= position @checks))
        (is (= (= position 1) (empty? calls)))
        (is (every? #(= :get (:method %)) calls))
        (is (= category (:anomaly/type observed)))
        (is (nil? (:load/quiescence observed)))
        (when (is (not (anomaly/anomaly? result)))
          (let [value (fixtures/check-lineage fixture result)]
            (is (not (str/includes? (pr-str value) fixtures/secret-sentinel)))))))))

(defn- ^{:stratum 1} critical-root-faults! [fixture]
  (let [routes (fixtures/routes fixture (:pod fixture))]
    (doseq [failure [(InterruptedException.) (AssertionError.)]
            fault [failure (IOException. failure)]]
      (let [confirm! (partial fail-root! target/confirm! (atom 0) 1 fault)
            thrown (try+ (with-redefs [target/confirm! confirm!] (fixtures/retain fixture routes))
                         (catch Throwable cause cause))
            interrupted? (Thread/interrupted)]
        (is (identical? failure thrown))
        (is (= (instance? InterruptedException failure) interrupted?))))))

(defn- ^{:stratum 1} check-publication-failure [fixture]
  (with-redefs [artifact/publish! publication-refused!]
    (let [routes (fixtures/routes fixture (:pod fixture))
          [result _calls] (fixtures/retain fixture routes)
          output (get-in result [:anomaly/data :opsv/phase-output])]
      (is (anomaly/anomaly? result))
      (is (some? (:opsv/native-load-quiescence output)))
      (is (empty? (:opsv/phase-produced-artifact-refs output))))))

(deftest ^{:stratum 1} actual-inert-and-terminated-observations-are-retained-with-real-acknowledged-lineage-test
  (doseq [[expected transform] [[:not-started identity] [:terminated quiescence/terminated-pod]]]
    (fixtures/with-created (partial check-retained expected transform))))

(deftest ^{:stratum 1} unresolved-native-worker-state-is-retained-without-a-verification-or-recovery-claim-test
  (fixtures/with-created (partial check-retained :unresolved fixtures/unresolved)))

(deftest ^{:stratum 1} current-independent-plan-denial-prevents-all-provider-reads-and-new-artifact-acknowledgements-test
  (fixtures/with-created check-denied))

(deftest ^{:stratum 1} caller-approval-assertions-cannot-extend-the-closed-read-only-retention-contract-test
  (fixtures/with-created check-closed-input))

(defn- ^{:stratum 1} check-protected [fixture]
  (let [value (check-retained :not-started fixtures/secret-bearing fixture)]
    (is (not (str/includes? (pr-str value) fixtures/secret-sentinel)))
    (is (seq (get-in value [:artifact/metadata :compliance/sensitive-findings])))))

(deftest ^{:stratum 1} a-foreign-live-uid-is-retained-as-failure-data-not-adopted-as-termination-test
  (fixtures/with-created check-read-failure))

(deftest ^{:stratum 1} a-published-observation-needs-bundle-acknowledgement-test
  (fixtures/with-created check-unacknowledged))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} root-failures-are-retained-without-adopting-a-partial-pod-observation
  (fixtures/with-created root-failures!))

(deftest ^{:stratum 2} root-interruptions-and-fatal-errors-escape-observation
  (fixtures/with-created critical-root-faults!))

(deftest ^{:stratum 2} publication-failure-preserves-the-protected-report-without-claiming-acknowledgement-test
  (fixtures/with-created check-publication-failure))

(deftest ^{:stratum 2} sensitive-native-annotations-are-protected-with-original-findings-retained-test
  (fixtures/with-created check-protected))

(comment
  (fixtures/with-created (partial check-retained :not-started identity)))
