;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-recovery-receipt-integration-test
  (:require [ai.miniforge.content-hash.interface :as hash]
            [ai.miniforge.phase-opsv.kubernetes-baseline-restoration-execution-fixtures :as restoration]
            [ai.miniforge.phase-opsv.kubernetes-load-recovery-execution-fixtures :as load]
            [ai.miniforge.phase-opsv.kubernetes-recovery-receipt :as receipt]
            [ai.miniforge.phase-opsv.recovery-plan-retention-fixtures :as retention]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} rebind [record request]
  (-> record
      (assoc-in [:effect/proposal :kubernetes/request] request)
      (assoc-in [:effect/proposal :opsv/experiment :opsv/payload-hash] (hash/content-hash request))))

(defn- ^{:stratum 0} corrupted-requests [request]
  (let [revision (if (= :delete (:method request))
                   [:body "preconditions" "resourceVersion"]
                   [:body 1 "value"])]
    [(update request :path str (random-uuid))
     (dissoc request :body)
     (assoc request :method :get)
     (assoc-in request revision nil)
     (assoc-in request revision " ")]))

(defn- ^{:stratum 0} invalid-records [record]
  (let [proposal :effect/proposal]
    [(assoc record :effect/state :unknown-outcome)
     (assoc record :effect/authority :unenforced)
     (assoc record :effect/grant-id nil)
     (assoc record :effect/id (random-uuid))
     (assoc-in record [proposal :workflow-run/id] (random-uuid))
     (assoc-in record [proposal :opsv/experiment :verification/id] (random-uuid))
     (assoc-in record [proposal :opsv/experiment :kubernetes/deployment-name] (str (random-uuid)))
     (assoc-in record [proposal :opsv/experiment :comparison/artifact-ref] (random-uuid))
     (assoc-in record [proposal :opsv/experiment :opsv/resources 0 :name] (str (random-uuid)))
     (assoc-in record [proposal :opsv/experiment :opsv/resources 0 :uid] (str (random-uuid)))]))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-receipt [operation execute! {:keys [pod record] :as fixture}]
  (let [reference (retention/read-plan fixture)
        [result] (execute! fixture)
        observed (when pod {:load/pod pod :load/creation-record record})
        confirmed? (partial receipt/succeeded? reference observed operation)
        request (get-in result [:effect/proposal :kubernetes/request])]
    (is (= :succeeded (:effect/state result)))
    (is (true? (confirmed? result)))
    (doseq [invalid (invalid-records result)]
      (is (not (confirmed? invalid))))
    (doseq [altered (corrupted-requests request)]
      (is (not (confirmed? (rebind result altered)))))
    (when pod
      (let [later (assoc-in observed [:load/pod "metadata" "resourceVersion"] (str (random-uuid)))
            replaced (assoc-in later [:load/pod "metadata" "uid"] (str (random-uuid)))]
        (is (true? (receipt/succeeded? reference later operation result)))
        (is (not (receipt/succeeded? reference replaced operation result)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} exact-wire-requests-are-required-even-with-matching-digests
  (doseq [operation [:stop-load :cleanup-load]]
    (testing (name operation)
      (load/with-input operation (partial check-receipt operation (partial load/execute operation)))))
  (restoration/with-input (partial check-receipt :restore-baseline restoration/execute)))
