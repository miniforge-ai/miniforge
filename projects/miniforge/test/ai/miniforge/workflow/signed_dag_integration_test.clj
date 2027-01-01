;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.signed-dag-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.interface.workflow-start :as start]
            [ai.miniforge.control-plane.workflow-identity-fixtures :as fixture]
            [ai.miniforge.execution-grant.run-authority-native-fixtures :as native]
            [ai.miniforge.logging.interface :as log]
            [ai.miniforge.workflow.chain-current-lifecycle-support :as support]
            [ai.miniforge.workflow.delegated-child-fixtures :as delegated]
            [ai.miniforge.workflow.interface.signed-dag :as dag]
            [ai.miniforge.workflow.messages :as messages]
            [babashka.fs :as fs]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} graph [owner a b c d]
  (let [task (fn [id deps] {:task/id id :task/deps deps :task/description "Implement"})]
    {:owner owner :definition {:workflow/id :build :workflow/version "1"}
     :input {} :branch "base" :backend :fixture :max-parallel 2
     :tasks {a (task a []) b (task b []) c (task c [a b]) d (task d [c])}}))

(defn- ^{:stratum 0} launched! [{:keys [host parent] :as sample} dir sent results fault request data intent]
  (let [id (:workflow/id request)
        directory (support/directory dir (str id))
        definition (cond-> (:definition data) (= :definition fault) (assoc :workflow/name "different"))
        ;; The controller serializes the bounded handoff for this parent.
        ;; Completion below remains outside the parent's exclusion.
        owner (locking parent
                (delegated/delegate! sample directory id intent definition))]
    (is (= parent (:dag/parent request)))
    (is (= id (:workflow/id owner)) (str (:anomaly/type owner)))
    (when (= id (:workflow/id owner))
      (swap! sent assoc (:task/id request) [id data])
      (swap! results assoc request (delegated/complete! directory (:controller host) owner))
      true)))

(defn- ^{:stratum 0} projected [a fault request owner _]
  (let [task (:task/id request)]
    (cond-> {:execution/id (:workflow/id owner) :execution/mode :governed
             :execution/status :completed :execution/artifacts [task]
             :execution/task-branch (str "task/" task)
             :execution/pushed-sha (apply str (repeat 40 (if (= a task) "1" "2")))}
      (= :inner-failure fault) (assoc :result {:status :failed})
      (= :conflicting-status fault) (assoc :step/status :failed)
      (= :missing fault) (dissoc :execution/pushed-sha)
      (= :wrong-id fault) (assoc :execution/id (random-uuid))
      (= :unpublished fault) (assoc :execution/unpublished-phases [:build]))))

(defn- ^{:stratum 0} refused! [host actor plan a b sent]
  (doseq [target [nil (dissoc host :launch-child!)
                  (assoc-in host [:controller :qualified-target?] (constantly false))
                  (assoc host :authorize-plan? (constantly :uncertain))
                  (assoc host :read-plan! (constantly (assoc plan :backend nil)))
                  (assoc host :read-plan! (constantly (assoc-in plan [:definition :workflow/version] "2")))
                  (assoc host :read-plan! (constantly (assoc-in plan [:tasks a :task/deps] [(random-uuid)])))
                  (assoc host :read-plan! (constantly (-> plan
                                                          (assoc-in [:tasks a :task/deps] [b])
                                                          (assoc-in [:tasks b :task/deps] [a]))))]]
    (is (anomaly/any-anomaly? (dag/execute! target actor))))
  (is (empty? @sent)))

(defn- ^{:stratum 0} check-merge! [answer sent a b c d]
  (let [ids (:dag/child-runs answer)
        parents (get-in sent [c 1 :workspace :workspace/merge-parents])]
    (is (true? (:success? answer)))
    (is (= #{a b c d} (set (:artifacts answer))))
    (is (= ids (update-vals sent first)))
    (is (= 4 (count (set (vals ids)))))
    (is (= [(ids a) (ids b)] (mapv :execution/id (get-in sent [c 1 :parents]))))
    (is (= [{:execution/id (ids c) :execution/task-branch (str "task/" c)
             :execution/pushed-sha (apply str (repeat 40 "2"))}]
           (get-in sent [d 1 :parents])))
    (is (every? uuid? (vals ids)))
    (is (= [(str "task/" a) (str "task/" b)] (mapv :branch parents)))
    (is (= [(apply str (repeat 40 "1")) (apply str (repeat 40 "2"))] (mapv :commit-sha parents)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} ^:integration authenticated-dag-children
  (native/call-with-root
   (fn [root]
     (fs/with-temp-dir [dir {:prefix "signed-dag-"}]
       (let [{:keys [host actor request submitted] :as sample} (fixture/scenario root (support/directory dir "parent"))
             _ (is (= ::fixture/launched ((start/launcher host) request actor)))
             parent (second (first @submitted))
             [a b c d] (repeatedly 4 random-uuid)
             plan (graph parent a b c d)
             [logger _] (log/collecting-logger)]
         (doseq [fault [nil :definition :wrong-id :unpublished :missing :inner-failure :conflicting-status]]
           (let [sent (atom {})
                 results (atom {})
                 approved (if fault (-> plan (update :tasks dissoc b) (assoc-in [:tasks c :task/deps] [a])) plan)
                 target {:controller (:controller host) :logger logger
                         :read-plan! (constantly approved)
                         :authorize-plan? (fn [principal resolved _] (= [actor parent] [principal (:owner resolved)]))
                         :launch-child! (partial launched! (assoc sample :parent parent) dir sent results fault)
                         :read-completion! (fn [r] (get @results r))
                         :verified-result! (partial projected a fault)}]
             (when-not fault (refused! target actor plan a b sent))
             (let [answer (dag/execute! target actor)]
               (if fault
                 (do (is (false? (:success? answer)))
                     (is (= [{:task-id a :message (messages/t :dag/unverified-child)}]
                            (:task-failures answer)) (str fault))
                     (is (= #{a} (set (keys @sent))))
                     (is (empty? (:dag/child-runs answer))))
                 (check-merge! answer @sent a b c d))))))))))

(comment ::dag-children)
