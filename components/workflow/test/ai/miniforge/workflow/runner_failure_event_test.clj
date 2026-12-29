;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.runner-failure-event-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.response.interface :as response]
            [ai.miniforge.workflow.messages :as messages]
            [ai.miniforge.workflow.runner-failure-event :as facts]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} context [error]
  {:execution/current-phase :opsv/verify :execution/errors [error]})

(deftest ^{:stratum 0} missing-failure-facts-remain-explicitly-unknown
  (let [data (facts/data {})]
    (is (= :failure.class/unknown (get-in data [:options :failure/class])))
    (is (= (messages/t :status/failed) (get-in data [:error :message])))
    (is (nil? (facts/reason {})) "no default: a DAG task falls back to its own")
    (is (not (contains? (:options data) :workflow/failure-phase)))))

(deftest ^{:stratum 0} native-string-errors-retain-their-diagnostic
  (let [message "Deployment configuration is invalid"]
    (doseq [phase [{:name :deploy :result {:status :error :error message}}
                   {:name :deploy :error message}]]
      (let [ctx {:execution/errors [] :phase phase}
            data (facts/data ctx)]
        (is (= message (get-in data [:error :message])))
        (is (= :deploy (get-in data [:options :workflow/failure-phase])))
        (is (= [] (get-in data [:error :errors])))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} canonical-exception-provenance-determines-the-failure-class
  (let [cause (anomaly/exception-anomaly :fault "Socket stalled"
                                         (java.net.SocketTimeoutException. "Socket stalled"))
        data (facts/data (context cause))]
    (is (= :failure.class/timeout (get-in data [:options :failure/class])))
    (is (= cause (get-in data [:error :anomaly])))
    (is (= [cause] (get-in data [:error :errors])))))

(deftest ^{:stratum 1} canonical-and-legacy-causes-use-the-runtime-taxonomy
  (doseq [cause [(anomaly/anomaly :timeout "Connection refused" {})
                 (response/make-anomaly :anomalies/timeout "Connection refused")]]
    (let [error {:message "Connection refused" :anomaly cause}
          data (facts/data (context error))]
      (is (= :failure.class/timeout (get-in data [:options :failure/class])))
      (is (= :opsv/verify (get-in data [:options :workflow/failure-phase])))
      (is (= [error] (get-in data [:error :errors])))
      (is (= cause (get-in data [:error :anomaly]))))))

(deftest ^{:stratum 1} native-phase-anomaly-supplies-the-missing-execution-error
  (let [cause (anomaly/anomaly :unavailable "Provider unavailable" {})
        ctx (-> (context nil)
                (assoc :execution/errors [])
                (assoc-in [:execution/phase-results :opsv/verify :result :output] cause))
        data (facts/data ctx)]
    (is (= :failure.class/external (get-in data [:options :failure/class])))
    (is (= (:anomaly/message cause) (get-in data [:error :message]) (facts/reason ctx)))
    (is (= cause (get-in data [:error :anomaly])))))

(deftest ^{:stratum 1} latest-execution-error-takes-precedence-over-earlier-phase-failure
  (let [cause (anomaly/anomaly :timeout "Previous timeout" {})
        ctx (-> (context {:phase :opsv/actuate :message "Budget exhausted"})
                (assoc-in [:phase :error] cause)
                (assoc-in [:phase :result :error] {:message "Earlier phase failure"})
                (assoc-in [:phase :result :output] cause))
        data (facts/data ctx)]
    (is (= "Budget exhausted" (get-in data [:error :message])))
    (is (= :opsv/actuate (get-in data [:options :workflow/failure-phase])))
    (is (= :failure.class/resource (get-in data [:options :failure/class])))))

(deftest ^{:stratum 1} failure-class-is-the-class-the-failed-event-reports
  (let [message "Socket stalled"
        cause (anomaly/exception-anomaly :fault message
                                         (java.net.SocketTimeoutException. message))
        ctx (context cause)]
    (is (= :failure.class/timeout (facts/failure-class ctx)))
    (is (= (get-in (facts/data ctx) [:options :failure/class]) (facts/failure-class ctx)))
    (is (= :failure.class/unknown (facts/failure-class {})))))
