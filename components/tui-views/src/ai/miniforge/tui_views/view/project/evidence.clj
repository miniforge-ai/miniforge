;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.tui-views.view.project.evidence
  "Show a selected workflow's reported verdicts without inferring them from gate events."
  (:require [ai.miniforge.tui-views.messages :as msg]
            [ai.miniforge.tui-views.view.project.tree-sections :as sections]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} section [title label]
  [(sections/tree-node (msg/t title) 0 true)
   (sections/tree-node label 1)])

(defn- ^{:stratum 0} phase-node [{:keys [phase status]}]
  (let [suffix (case status
                 :running (msg/t :phase/running)
                 :success (msg/t :phase/passed)
                 :failed (msg/t :phase/failed)
                 nil)]
    (sections/tree-node (str (name phase) suffix) 1)))

(defn- ^{:stratum 0} validation-label [{:keys [passed? errors]}]
  (case passed?
    true (msg/t :evidence/all-gates-passed)
    false (if (and (sequential? errors) (seq errors))
            (msg/t :evidence/error-count {:count (count errors)})
            (msg/t :evidence/validation-failed))
    (msg/t :evidence/no-validation)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} intent-nodes [evidence]
  (section :evidence/intent (or (get-in evidence [:intent :description]) (msg/t :evidence/no-intent))))

(defn ^{:stratum 1} phase-nodes [phases]
  (into [(sections/tree-node (msg/t :evidence/phases) 0 true)] (map phase-node) phases))

(defn ^{:stratum 1} validation-nodes [evidence]
  (section :evidence/validation (validation-label (:validation evidence))))

(defn ^{:stratum 1} policy-evidence-nodes [evidence]
  (section :evidence/policy
           (case (get-in evidence [:policy :compliant?])
             true (msg/t :evidence/policy-compliant)
             false (msg/t :evidence/policy-violations)
             (msg/t :evidence/no-policy))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} detail-nodes [{:keys [evidence phases]}]
  (into [] cat [(intent-nodes evidence) (phase-nodes phases)
                (validation-nodes evidence) (policy-evidence-nodes evidence)]))

(comment (detail-nodes {}))
