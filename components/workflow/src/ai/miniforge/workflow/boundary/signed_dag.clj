;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.boundary.signed-dag
  "Use the DAG scheduler only with a controller-resolved graph and delegated tasks."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.phase.interface :as phase]
            [ai.miniforge.workflow.boundary.signed-child :as child]
            [ai.miniforge.workflow.dag-loop :as scheduler]
            [ai.miniforge.workflow.dag-plan :as dag-plan]
            [ai.miniforge.workflow.dag-task-execution :as execution]
            [ai.miniforge.workflow.messages :as messages]
            [ai.miniforge.workflow-identity.interface :as identity]
            [clojure.string :as str]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} refused []
  (anomaly/anomaly :unauthorized (messages/t :dag/unverified-child) {}))

(defn- ^{:stratum 0} graph? [tasks]
  (and (map? tasks) (seq tasks)
       (every? (fn [[id task]]
                 (let [deps (:task/deps task)]
                   (and (uuid? id) (= id (:task/id task)) (vector? deps)
                        (= (count deps) (count (set deps)))
                        (not (some #{id} deps))
                        (every? #(contains? tasks %) deps))))
               tasks)
       (pos-int? (:levels (dag-plan/traverse-levels (keys tasks) (update-vals tasks :task/deps))))))

(defn- ^{:stratum 0} approved? [{:keys [controller authorize-plan?]} actor {:keys [owner definition] :as plan}]
  (let [id (:workflow/id owner)
        signed (:identity (identity/load-admission controller id))
        claims (:identity/claims signed)]
    (and signed (uuid? (:workflow/attempt-id owner)) (pos-int? (:authority/fence-generation owner))
         (= (:workflow/identity-digest owner) (:identity/digest signed))
         (= :governed (:execution/mode claims))
         (= (identity/declaration-digest definition) (:workflow/definition-digest claims))
         (true? (authorize-plan? actor plan claims)))))

(defn- ^{:stratum 0} confirmed [{:keys [controller read-completion! verified-result!]} request expected]
  (let [{:keys [owner receipt] :as proof} (read-completion! request)]
    (when (and (map? proof) (= #{:owner :receipt} (set (keys proof)))
               (child/matches? controller request expected owner receipt))
      (let [{:execution/keys [id status mode task-branch pushed-sha artifacts] :as result}
            (verified-result! request owner receipt)]
        (when (and (= id (:workflow/id request)) (= :completed status) (= :governed mode)
                   (not (anomaly/any-anomaly? result)) (phase/succeeded? result)
                   (not-any? #(contains? result %) [:status :step/status :chain/status])
                   (string? task-branch) (not (str/blank? task-branch))
                   (string? pushed-sha) (re-matches #"[0-9a-f]{40}(?:[0-9a-f]{24})?" pushed-sha)
                   (empty? (:execution/unpublished-phases result)) (vector? artifacts) (seq artifacts))
          (select-keys result [:execution/id :execution/status :execution/mode :execution/task-branch
                               :execution/pushed-sha :execution/artifacts :execution/metrics
                               :execution/phase-results]))))))

(defn- ^{:stratum 0} failed []
  {:execution/status :failed :execution/errors [{:message (messages/t :dag/unverified-child)}]})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} dispatch! [{:keys [host plan approved? children]} definition inputs options]
  (try+
    (let [task (:task/id inputs)
          id (random-uuid)
          request {:workflow/id id :dag/parent (:owner plan) :task/id task
                   :step/workflow-id (:workflow/id definition)
                   :step/workflow-version (:workflow/version definition)
                   :step/workflow-digest (identity/declaration-digest definition)}
          spec (get (:tasks plan) task)
          parents (mapv @children (:task/deps spec))
          data {:definition definition :inputs inputs :task spec :parents parents
                :backend (:backend plan)
                :workspace (select-keys options [:branch :workspace/merge-parents :release/base-branch])}
          digest (identity/declaration-digest {:dag/child request :dag/data data})
          intent {:dag/declaration-digest digest}
          expected (identity/declaration-digest intent)]
      (or (when (and spec (every? some? parents) (= :governed (:execution-mode options)) (approved?)
                     (true? ((:launch-child! host) request data intent)))
            (when-let [result (confirmed host request expected)]
              (when (approved?)
                (swap! children assoc task (select-keys result [:execution/id :execution/task-branch :execution/pushed-sha]))
                result)))
          (failed)))
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      (failed))
    (catch map? _ (failed))
    (catch Exception _ (failed))))

(defn- ^{:stratum 1} schedule! [logger {:keys [owner definition tasks input branch backend max-parallel]} run! children]
  (let [context {:workflow-id (:workflow/id owner) :execution/id (:workflow/id owner)
                 :execution/workflow definition :execution/input input :llm-backend backend
                 :execution/opts {:execution-mode :governed :branch branch}
                 :execution/run-pipeline-fn run! :max-parallel max-parallel}
        result (scheduler/execute-dag-loop tasks context logger execution/execute-single-task)]
    (if (and (:success? result) (not= (set (keys tasks)) (set (keys @children))))
      (refused)
      (-> result (dissoc :sub-workflow-ids) (assoc :dag/child-runs (update-vals @children :execution/id))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} execute! [{:keys [controller read-plan! logger] :as host} actor]
  (try+
    (let [{:keys [tasks definition input branch backend max-parallel] :as plan}
          (when (and (some? actor) logger (identity/qualified-controller? controller)
                     (every? #(fn? (% host)) [:read-plan! :authorize-plan? :launch-child!
                                              :read-completion! :verified-result!]))
            (read-plan! actor))
          allowed? (partial approved? host actor plan)]
      (if (and (map? plan) (not (anomaly/any-anomaly? plan)) (graph? tasks)
               (map? definition) (map? input) (string? branch) (not (str/blank? branch))
               (keyword? backend) (pos-int? max-parallel) (allowed?))
        (let [children (atom {})
              run! (partial dispatch! {:host host :plan plan :approved? allowed? :children children})]
          (schedule! logger plan run! children))
        (refused)))
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      (refused))
    (catch map? _ (refused))
    (catch Exception _ (refused))))

(comment ::controller-dag)
