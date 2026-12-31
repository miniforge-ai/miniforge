;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.signed-chain-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.interface.workflow-start :as start]
            [ai.miniforge.control-plane.workflow-identity-fixtures :as fixture]
            [ai.miniforge.event-stream.interface :as events]
            [ai.miniforge.execution-grant.run-authority-native-fixtures :as native]
            [ai.miniforge.workflow.chain-current-lifecycle-support :as support]
            [ai.miniforge.workflow.delegated-child-fixtures :as delegated]
            [ai.miniforge.workflow.interface.signed-chain :as chain]
            [ai.miniforge.workflow.loader :as loader]
            [ai.miniforge.workflow.runner :as runner]
            [babashka.fs :as fs]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [throw+ try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private definition
  {:chain/id :fixture :chain/version "1"
   :chain/steps [{:step/id :first :step/workflow-id :build :step/input-bindings {:task :chain/input.task}}
                 {:step/id :second :step/workflow-id :build
                  :step/input-bindings {:prior [:prev/last-phase-result :value]}}]})

(defn- ^{:stratum 0} output [fault calls request owner receipt]
  (swap! calls conj request)
  (is (= (:workflow/id owner) (:workflow/id receipt)))
  {:execution/id (if (= :output fault) (random-uuid) (:workflow/id request))
   :execution/output {:last-phase-result {:value "verified"}}})

(defn- ^{:stratum 0} proof [fault results request]
  (let [result (get @results request)]
    (case fault
      :owner (assoc-in result [:owner :workflow/attempt-id] (random-uuid))
      :receipt (assoc-in result [:receipt :message] "wrong")
      :missing nil
      result)))

(defn- ^{:stratum 0} dispatch! [{:keys [host] :as sample} dir fault launched results request inputs intent]
  (when (and (= :throws fault) (= :second (:step/id request)))
    (throw+ {:cause :launcher-failed}))
  (let [id (:workflow/id request)
        directory (support/directory dir (str id))
        approved (if (= :intent fault) {:chain/declaration-digest "different"} intent)
        owner (delegated/delegate! sample directory id approved {:workflow/id :build :workflow/version "1"})]
    (is (= id (:workflow/id owner)))
    (when (= id (:workflow/id owner))
      (swap! launched conj [request inputs])
      (swap! results assoc request (delegated/complete! directory (:controller host) owner))
      (if (= :ack fault) :unknown true))))

(defn- ^{:stratum 0} verify-throw! [result launched outputs events]
  (let [steps (:chain/step-results result)
        edge (first (:chain/edges result))]
    (is (= :failed (:chain/status result)))
    (is (= 1 (count launched) (count outputs)))
    (is (= [:chain/started :chain/step-started :chain/step-completed :chain/step-started
            :chain.edge/started :chain.edge/completed :chain/step-failed :chain/failed]
           (mapv :event/type events)))
    (is (= :completed (:edge/status edge)))
    (is (= (mapv :step/execution-id steps) [(:edge/from-workflow-id edge) (:edge/to-workflow-id edge)]))
    (is (= [edge] (:step/edges (second steps))))
    (is (= 1 (count (:step/bindings (second steps)))))
    (let [binding (first (:step/bindings (second steps)))]
      (is (= "verified" (:binding/value binding)))
      (is (= [(assoc binding :binding/source-workflow-id (:edge/from-workflow-id edge)
                     :binding/source-output-path "[:prev/last-phase-result :value]")]
             (:edge/bindings edge))))))

(defn- ^{:stratum 0} verify-result! [fault result launched outputs events]
  (let [ids (mapv (comp :workflow/id first) launched)]
    (is (= ids (mapv :workflow/id (filter #(= :chain/step-started (:event/type %)) events))))
    (is (= ids (mapv :step/execution-id (:chain/step-results result))))
    (is (= {:task "private"} (second (first launched))))
    (if fault
      (do (is (= :failed (:chain/status result)))
          (is (= 1 (count launched)))
          (is (= (if (= :output fault) 1 0) (count outputs))))
      (do (is (= :completed (:chain/status result)))
          (is (= 2 (count (set ids))))
          (is (= (first ids) (:chain/upstream-workflow-id (first (second launched)))))
          (is (= {:prior "verified"} (second (second launched))))
          (is (= (mapv first launched) outputs))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} ^:integration signed-steps-need-both-delegation-and-confirmed-results
  (native/call-with-root
   (fn [root]
     (fs/with-temp-dir [dir {:prefix "signed-chain-"}]
       (let [{:keys [host request actor submitted] :as sample} (fixture/scenario root (support/directory dir "parent"))
             _ (is (= ::fixture/launched ((start/launcher host) request actor)))
             parent (second (first @submitted))
             source (assoc sample :parent parent)
             stream (events/create-current-event-stream {:journal-directory (support/directory dir "journal")})
             opts {:chain/event-stream stream :chain/retention-directory (support/directory dir "retained")}
             input {:task "private"}
             legacy (atom [])]
         (try+
           (with-redefs [runner/run-pipeline (partial support/unexpected legacy)
                         loader/load-workflow (partial support/unexpected legacy)]
             (doseq [fault [nil :ack :intent :receipt :owner :output :missing :version :throws]]
               (let [launched (atom [])
                     outputs (atom [])
                     results (atom {})
                     ports {:controller (:controller host)
                            :authorize-chain? (fn [record value] (and (= input value) (= :fixture (:chain/definition-id record))))
                            :pinned-version (constantly (if (= :version fault) "2" "1"))
                            :launch-child! (partial dispatch! source dir fault launched results)
                            :read-completion! (partial proof fault results)
                            :verified-output! (partial output fault outputs)}
                     run! (fn [target] (chain/run! target definition input opts))]
                 (when-not fault
                   (doseq [target [nil (dissoc ports :read-completion!)
                                   (assoc-in ports [:controller :qualified-target?] (constantly false))
                                   (assoc ports :authorize-chain? (constantly :unknown))]]
                     (is (anomaly/any-anomaly? (run! target))))
                   (is (= :failed (:chain/status (run! (assoc ports :pinned-version (constantly "latest"))))))
                   (is (empty? @launched)))
                 (let [result (run! ports)
                       history (events/get-events stream {:scope (support/scope result)})]
                   (if (= :throws fault)
                     (verify-throw! result @launched @outputs history)
                     (verify-result! fault result @launched @outputs history)))))
             (is (empty? @legacy)))
           (finally (events/close-current-event-stream! stream))))))))

(comment ::signed-chain)
