;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.tui-views.view.project.tree-sections
  "Tree widget nodes and the CI and policy sections shared by detail projections."
  (:require [ai.miniforge.tui-views.messages :as msg]
            [ai.miniforge.tui-views.palette :as palette]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} tree-node
  "Build a tree node for the tree widget.
   Optional :fg sets per-node color (theme-independent status color)."
  ([label depth] (tree-node label depth false))
  ([label depth expandable?] {:label label :depth depth :expandable? expandable?})
  ([label depth expandable? fg] (assoc (tree-node label depth expandable?) :fg fg)))

(defn ^{:stratum 0} severity-prefix [severity]
  (case severity
    :critical (msg/t :violation/severity-critical) :high (msg/t :violation/severity-high)
    :medium   (msg/t :violation/severity-medium)   :low  (msg/t :violation/severity-low)
    :info (msg/t :violation/severity-info)
    (msg/t :violation/severity-unknown)))

(defn ^{:stratum 0} severity-color [severity]
  (case severity
    :critical palette/status-fail :high palette/status-fail
    :medium   palette/status-warning :low palette/status-warning
    :info palette/status-info nil))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} ci-check-node
  "Build a tree node for a single CI check result."
  [{:keys [name conclusion]}]
  (let [icon (case conclusion
               :success :ci/check-success
               :failure :ci/check-failure
               :neutral :ci/check-neutral
               :ci/check-pending)
        fg   (case conclusion :success palette/status-pass :failure palette/status-fail nil)]
    (tree-node (msg/t icon {:name name}) 2 false fg)))

(defn- ^{:stratum 1} pack-detail-nodes
  "Build detail child nodes for a pack at depth 3.
   Packs may be strings (name only) or maps with :name, :version, :description."
  [pack]
  (if (map? pack)
    (cond-> []
      (:version pack)     (conj (tree-node (msg/t :policy/pack-version {:version (:version pack)}) 3))
      (:description pack) (conj (tree-node (str "  " (:description pack)) 3)))
    []))

(defn ^{:stratum 1} severity-summary-nodes
  "Build a summary node listing violation counts by severity."
  [summary]
  (when summary
    (let [parts (cond-> []
                  (pos? (:critical summary 0)) (conj (msg/t :violation/count-critical {:count (:critical summary)}))
                  (pos? (:high summary 0))     (conj (msg/t :violation/count-high {:count (:high summary)}))
                  (pos? (:medium summary 0))   (conj (msg/t :violation/count-medium {:count (:medium summary)}))
                  (pos? (:low summary 0))      (conj (msg/t :violation/count-low {:count (:low summary)}))
                  (pos? (:info summary 0))     (conj (msg/t :violation/count-info {:count (:info summary)})))]
      (when (seq parts)
        [(tree-node (msg/t :violation/summary {:parts (str/join ", " parts)}) 1)]))))

(defn- ^{:stratum 1} violation-detail-nodes
  "Build detail child nodes for a single violation at depth 3."
  [v]
  (let [artifact  (:artifact-path v)
        rule-id   (:rule-id v)
        det-type  (:detection-type v)
        matches   (:matches v [])]
    (cond-> []
      artifact (conj (tree-node (msg/t :violation/file {:path artifact}) 3))
      rule-id  (conj (tree-node (msg/t :violation/rule {:rule (str rule-id)}) 3))
      det-type (conj (tree-node (msg/t :violation/type {:type (name det-type)}) 3))
      (seq matches)
      (into (mapv (fn [m]
                    (tree-node (msg/t :violation/match-location
                                      {:line   (:line m "?")
                                       :column (:column m "?")
                                       :text   (or (:context m) (:text m) "")})
                               3))
                  matches)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} ci-section-nodes
  "Build CI status header + individual check nodes."
  [ci-status ci-checks]
  (let [ci-fg (case ci-status :passed palette/status-pass :failed palette/status-fail palette/status-warning)]
    (into [(tree-node (msg/t :ci/status
                             {:status (case ci-status
                                        :passed  (msg/t :ci/passed)
                                        :failed  (msg/t :ci/failed)
                                        :running (msg/t :ci/running)
                                        (msg/t :ci/pending))})
                      1 true ci-fg)]
          (mapv ci-check-node ci-checks))))

(defn ^{:stratum 2} packs-applied-nodes
  "Build tree nodes for policy packs applied.
   Each pack is expandable if it has version or description detail."
  [packs]
  (when (seq packs)
    (into [(tree-node (msg/t :policy/packs-applied {:count (count packs)}) 1 true)]
          (mapcat (fn [pack]
                    (let [pack-name (if (map? pack) (or (:name pack) (str pack)) (str pack))
                          details   (pack-detail-nodes pack)
                          expandable? (seq details)]
                      (into [(tree-node (str "  " pack-name) 2 (boolean expandable?))]
                            details)))
                  packs))))

(defn ^{:stratum 2} violation-nodes
  "Build tree nodes for individual policy violations.
   Each violation is expandable with detail children showing artifact path,
   rule ID, detection type, and match locations."
  [violations]
  (when (seq violations)
    (into [(tree-node (msg/t :violation/header {:count (count violations)}) 1 true)]
          (mapcat (fn [v]
                    (let [details (violation-detail-nodes v)
                          expandable? (seq details)]
                      (into [(tree-node (str (severity-prefix (:severity v))
                                             (or (:message v) (name (get v :rule-id "")))
                                             (when (:auto-fixable? v) (msg/t :violation/auto-fix)))
                                        2 (boolean expandable?) (severity-color (:severity v)))]
                            details)))
                  violations))))

(comment (tree-node (msg/t :ci/pending) 0))
