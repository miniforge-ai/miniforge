;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.tui-views.view.project
  "Data projection functions for the view-spec interpreter.

   Each projection takes (model) -> data suitable for a widget.
   These are the 'subscriptions' in Elm/re-frame terminology —
   pure functions that derive widget data from the model.

   Registered by keyword so screens.edn can reference them.

   Delegates to:
     .project.helpers — pure formatting, readiness/risk derivation, recommendations
     .project.trees   — tree node builders, composite tree projections

   Layer 0: Re-exports from sub-namespaces for backward compatibility.
   Layer 1: Model projections (workflow rows, PR rows, artifacts, kanban, repos).
   Layer 2: Context functions and monitor-zone projections.
   Layer 3: Projection registry (keyword -> projection fn).
   Layer 4: get-projection lookup.
   (Over the 3-layer budget; Wave 2 namespace-split candidate.)"
  (:require
   [clojure.string :as str]
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.tui-views.messages :as msg]
   [ai.miniforge.tui-views.model :as model]
   [ai.miniforge.tui-views.palette :as palette]
   [ai.miniforge.tui-views.view.project.helpers :as helpers]
   [ai.miniforge.tui-views.view.project.supervisory :as supervisory]
   [ai.miniforge.tui-views.view.project.trees :as trees]))

;------------------------------------------------------------------------------ Layer 0

;; Config — loaded once at namespace init
(def ^{:stratum 0} ^:private size-display-config
  "Change-size color thresholds from governance/risk.edn."
  (get-in (config/load-governance-config :risk) [:change-size :display]
          {:red 1000 :yellow 500 :green 200}))

;; Re-exports — external code refers to these via project/<fn>
;; helpers re-exports
(def ^{:stratum 0} memoize-by              helpers/memoize-by)

(def ^{:stratum 0} safe-format-time        helpers/safe-format-time)

(def ^{:stratum 0} status-char             helpers/status-char)

(def ^{:stratum 0} format-progress-bar     helpers/format-progress-bar)

(def ^{:stratum 0} readiness-bar           helpers/readiness-bar)

(def ^{:stratum 0} readiness-blockers-summary helpers/readiness-blockers-summary)

(def ^{:stratum 0} risk-label              helpers/risk-label)

(def ^{:stratum 0} readiness-state         helpers/readiness-state)

(def ^{:stratum 0} readiness-blockers      helpers/readiness-blockers)

(def ^{:stratum 0} readiness-factors       helpers/readiness-factors)

(def ^{:stratum 0} derive-readiness        helpers/derive-readiness)

(def ^{:stratum 0} derive-risk             helpers/derive-risk)

(def ^{:stratum 0} group-workflows-with-headers helpers/group-workflows-with-headers)

(def ^{:stratum 0} readiness-indicator     helpers/readiness-indicator)

(def ^{:stratum 0} recommend               helpers/recommend)

(def ^{:stratum 0} labels                  helpers/labels)

(def ^{:stratum 0} recommend-action        helpers/recommend-action)

(def ^{:stratum 0} extract-pr-signals      helpers/extract-pr-signals)

(def ^{:stratum 0} derive-recommendation   helpers/derive-recommendation)

(def ^{:stratum 0} resolve-enrichment      helpers/resolve-enrichment)

(def ^{:stratum 0} policy-label            helpers/policy-label)

(def ^{:stratum 0} find-workflow-by-id     helpers/find-workflow-by-id)

(def ^{:stratum 0} workflow-matches-branch? helpers/workflow-matches-branch?)

(def ^{:stratum 0} find-linked-workflow    helpers/find-linked-workflow)

(def ^{:stratum 0} pr-state-label          helpers/pr-state-label)

;; trees re-exports
(def ^{:stratum 0} tree-node               trees/tree-node)

(def ^{:stratum 0} status-pass             trees/status-pass)

(def ^{:stratum 0} status-fail             trees/status-fail)

(def ^{:stratum 0} status-warning          trees/status-warning)

(def ^{:stratum 0} status-info             trees/status-info)

(def ^{:stratum 0} readiness-state-color   trees/readiness-state-color)

(def ^{:stratum 0} risk-level-color        trees/risk-level-color)

(def ^{:stratum 0} recommend-action-color  trees/recommend-action-color)

(def ^{:stratum 0} factor-label            trees/factor-label)

(def ^{:stratum 0} ci-check-node           trees/ci-check-node)

(def ^{:stratum 0} ci-section-nodes        trees/ci-section-nodes)

(def ^{:stratum 0} behind-main-node        trees/behind-main-node)

(def ^{:stratum 0} review-node             trees/review-node)

(def ^{:stratum 0} gates-section-nodes     trees/gates-section-nodes)

(def ^{:stratum 0} risk-factor-label       trees/risk-factor-label)

(def ^{:stratum 0} risk-factor-detail-nodes trees/risk-factor-detail-nodes)

(def ^{:stratum 0} severity-prefix         trees/severity-prefix)

(def ^{:stratum 0} severity-color          trees/severity-color)

(def ^{:stratum 0} packs-applied-nodes     trees/packs-applied-nodes)

(def ^{:stratum 0} severity-summary-nodes  trees/severity-summary-nodes)

(def ^{:stratum 0} violation-nodes         trees/violation-nodes)

(def ^{:stratum 0} policy-tree             trees/policy-tree)

(def ^{:stratum 0} gates-tree              trees/gates-tree)

(def ^{:stratum 0} intent-nodes            trees/intent-nodes)

(def ^{:stratum 0} phase-nodes             trees/phase-nodes)

(def ^{:stratum 0} validation-nodes        trees/validation-nodes)

(def ^{:stratum 0} policy-evidence-nodes   trees/policy-evidence-nodes)

(def ^{:stratum 0} resolve-detail-enrichment trees/resolve-detail-enrichment)

(def ^{:stratum 0} project-readiness-tree  trees/project-readiness-tree)

(def ^{:stratum 0} project-risk-tree       trees/project-risk-tree)

(def ^{:stratum 0} project-gate-list       trees/project-gate-list)

(def ^{:stratum 0} project-pr-summary      trees/project-pr-summary)

(def ^{:stratum 0} project-evidence-tree   trees/project-evidence-tree)

(def ^{:stratum 0} project-phase-tree      trees/project-phase-tree)

(def ^{:stratum 0} project-chat-messages   trees/project-chat-messages)

;; Model projections: workflow rows, PR rows, artifacts, kanban, repos
(defn- ^{:stratum 0} compute-workflow-rows
  "Expensive: filter, group, and format workflow data into table rows with headers.
   Returns the grouped row vector (without selection metadata)."
  [model]
  (let [wfs (vec (remove #(= :archived (:status %)) (:workflows model)))
        filtered (if-let [fi (:filtered-indices model)]
                   (vec (keep-indexed (fn [i wf] (when (contains? fi i) wf)) wfs))
                   wfs)
        [rows _] (helpers/group-workflows-with-headers filtered nil)]
    rows))

(defn- ^{:stratum 0} map-selected-to-visual
  "Cheap: map a logical selected-idx to the visual row index in grouped rows
   (skipping header rows). O(n) scan but n is small (number of rows on screen)."
  [rows selected-idx]
  (let [sel (or selected-idx 0)]
    (loop [entries rows wf-idx 0 row-idx 0]
      (if (empty? entries)
        row-idx
        (let [entry (first entries)]
          (if (:_header? entry)
            (recur (rest entries) wf-idx (inc row-idx))
            (if (= wf-idx sel)
              row-idx
              (recur (rest entries) (inc wf-idx) (inc row-idx)))))))))

(defn ^{:stratum 0} project-train-prs
  "Project train PRs for the table widget."
  [model]
  (let [train (get-in model [:detail :selected-train])
        prs (:train/prs train [])]
    (mapv (fn [pr]
            {:order (str (:pr/merge-order pr))
             :repo (get pr :pr/repo "")
             :pr (str "#" (:pr/number pr))
             :title (get pr :pr/title "")
             :status (some-> (:pr/status pr) name)
             :ci (some-> (:pr/ci-status pr) name)})
          prs)))

(defn ^{:stratum 0} project-artifacts
  "Project artifacts for the table widget."
  [model]
  (let [artifacts (get-in model [:detail :artifacts] [])]
    (mapv (fn [a]
            {:_id [:artifact (.indexOf ^java.util.List artifacts a)]
             :type (some-> (:type a) name)
             :name (or (:name a) (:path a) (msg/t :artifact/unnamed))
             :phase (some-> (:phase a) name)
             :size (get a :size "-")
             :status (some-> (:status a) name)
             :time (or (helpers/safe-format-time (:created-at a)) "")})
          artifacts)))

(defn ^{:stratum 0} project-kanban-columns
  "Project workflows into kanban columns."
  [model]
  (let [all-wfs (vec (remove #(= :archived (:status %)) (get model :workflows [])))
        blocked   (filterv #(= :blocked (:status %)) all-wfs)
        ready     (filterv #(#{:ready :pending} (:status %)) all-wfs)
        active    (filterv #(#{:running :implementing :pr-opening :responding} (:status %)) all-wfs)
        in-review (filterv #(#{:ci-running :review-pending} (:status %)) all-wfs)
        merging   (filterv #(#{:ready-to-merge :merging} (:status %)) all-wfs)
        done      (filterv #(#{:merged :success :completed :failed :skipped} (:status %)) all-wfs)]
    [{:title (msg/t :kanban/blocked) :color palette/status-fail
      :cards (mapv (fn [wf] {:label (:name wf) :status :blocked}) blocked)}
     {:title (msg/t :kanban/ready) :color palette/status-warning
      :cards (mapv (fn [wf] {:label (:name wf) :status :ready}) ready)}
     {:title (msg/t :kanban/active) :color palette/status-info
      :cards (mapv (fn [wf] {:label (:name wf) :status :running}) active)}
     {:title (msg/t :kanban/in-review) :color :magenta
      :cards (mapv (fn [wf] {:label (:name wf) :status :review}) in-review)}
     {:title (msg/t :kanban/merging) :color :blue
      :cards (mapv (fn [wf] {:label (:name wf) :status :merging}) merging)}
     {:title (msg/t :kanban/done) :color palette/status-pass
      :cards (mapv (fn [wf] {:label (:name wf) :status (get wf :status :success)}) done)}]))

(defn ^{:stratum 0} project-agent-output
  "Project agent output as tree nodes for the agent output panel.
   Splits and cleans raw agent content for readable display.
   Uses :_panel-cols (injected by interpreter) for word-wrapping."
  [model]
  (let [detail (:detail model)
        agent (:current-agent detail)
        output (get detail :agent-output "")
        panel-cols (get model :_panel-cols 80)
        wrap-width (max 20 (- panel-cols 4))]
    (if (empty? output)
      [(trees/tree-node (msg/t :agent/no-output) 0 false trees/status-info)]
      (let [agent-name (when agent (name (get agent :agent :agent)))
            header (when agent-name
                     [(trees/tree-node (str "[" agent-name "]") 0 false trees/status-warning)])
            lines (trees/clean-agent-content output)]
        (into (or header [])
              (mapcat (fn [line]
                        (mapv #(trees/tree-node % 0)
                              (helpers/wrap-text line wrap-width)))
                      lines))))))

(defn- ^{:stratum 0} browse-loading-message []
  ;; resolve the catalog vector at call time (not namespace load) to keep
  ;; require free of catalog I/O
  (let [sayings (msg/t :repo/browse-sayings)
        idx (mod (quot (System/currentTimeMillis) 2000)
                 (count sayings))]
    (nth sayings idx)))

;; Monitor zone projections — supervisory data → tree-node vectors
(defn- ^{:stratum 0} severity->color
  "Map attention severity to a palette color."
  [severity]
  (case severity
    :critical trees/status-fail
    :warning  trees/status-warning
    :info     trees/status-info
    nil))

(defn- ^{:stratum 0} status->glyph-color
  "Map workflow status to [glyph color-or-nil]."
  [status]
  (case status
    (:running)             ["●" trees/status-info]
    (:completed :success)  ["✓" trees/status-pass]
    :failed                ["✗" trees/status-fail]
    :pending               ["○" nil]
    ["?" nil]))

(defn ^{:stratum 0} project-monitor-pr-train
  "Project PR train and fleet summary as tree nodes."
  [model]
  (let [{:keys [train-active? train-merged train-total
                fleet-open fleet-ready fleet-monitored]}
        (supervisory/pr-train-strip model)]
    [(trees/tree-node
      (if train-active?
        (msg/t :monitor/train-active {:merged train-merged :total train-total})
        (msg/t :monitor/train-none))
      0 false (when train-active? trees/status-info))
     (trees/tree-node (msg/t :monitor/fleet-open {:count fleet-open}) 0)
     (trees/tree-node (msg/t :monitor/fleet-ready {:count fleet-ready}) 1 false
                      (when (pos? fleet-ready) trees/status-pass))
     (trees/tree-node (msg/t :monitor/fleet-monitored {:count fleet-monitored}) 1 false
                      (when (pos? fleet-monitored) trees/status-info))]))

(defn ^{:stratum 0} project-monitor-policy-health
  "Project policy health summary as tree nodes."
  [model]
  (let [{:keys [pass-rate total-evaluations passing-evaluations
                violations-by-category governance-counts]}
        (supervisory/policy-health model)
        rate-pct    (format "%.1f%%" (* 100.0 (or pass-rate 1.0)))
        rate-color  (cond
                      (>= (or pass-rate 1.0) 0.95) trees/status-pass
                      (>= (or pass-rate 1.0) 0.80) trees/status-warning
                      :else                         trees/status-fail)
        viols       (sort-by (comp - val) violations-by-category)
        {:keys [not-evaluated policy-passing policy-failing waived escalated]}
        governance-counts]
    (vec (concat
          [(trees/tree-node (msg/t :policy/pass-rate {:pct rate-pct}) 0 false rate-color)
           (trees/tree-node (msg/t :policy/evaluations
                                   {:total total-evaluations
                                    :passing passing-evaluations}) 0)]
          (when (seq viols)
            (into [(trees/tree-node (msg/t :policy/violations-header) 0)]
                  (mapv (fn [[cat cnt]]
                          (trees/tree-node (str "  " cat ": " cnt) 1 false trees/status-fail))
                        viols)))
          (when (some pos? [policy-passing policy-failing waived escalated not-evaluated])
            (into [(trees/tree-node (msg/t :policy/states-header) 0)]
                  (filter some?
                          [(when (pos? policy-passing)
                             (trees/tree-node (msg/t :policy/state-passing {:count policy-passing}) 1 false trees/status-pass))
                           (when (pos? policy-failing)
                             (trees/tree-node (msg/t :policy/state-failing {:count policy-failing}) 1 false trees/status-fail))
                           (when (pos? waived)
                             (trees/tree-node (msg/t :policy/state-waived {:count waived}) 1 false trees/status-warning))
                           (when (pos? escalated)
                             (trees/tree-node (msg/t :policy/state-escalated {:count escalated}) 1 false trees/status-fail))
                           (when (pos? not-evaluated)
                             (trees/tree-node (msg/t :policy/state-pending {:count not-evaluated}) 1))])))))))

;; Context functions (for tab-bar / title-bar text)
(defn ^{:stratum 0} ctx-workflow-count [model]
  (let [wfs (:workflows model)
        ts (:last-updated model)]
    (str "[" (count wfs) "]"
         (when ts
           (str " " (helpers/safe-format-time ts))))))

(defn ^{:stratum 0} ctx-pr-fleet-summary [model]
  (let [prs (:pr-items model [])
        filter-state (get model :pr-filter-state :open)
        repo-count (count (distinct (map :pr/repo prs)))
        merge-ready (count (filter (fn [pr]
                                     (let [r (or (:pr/readiness pr) (helpers/derive-readiness pr))]
                                       (:readiness/ready? r)))
                                   prs))]
    (msg/t :fleet/summary {:filter (str/upper-case (name filter-state))
                           :repos repo-count
                           :prs (count prs)
                           :ready merge-ready})))

(defn ^{:stratum 0} ctx-pr-detail-title [model]
  (let [pr-data (get-in model [:detail :selected-pr])]
    (msg/t :pr/detail-title
           {:repo (if (:pr/repo pr-data) (str (:pr/repo pr-data) " ") "")
            :number (:pr/number pr-data "?")
            :title (:pr/title pr-data "")})))

(defn ^{:stratum 0} ctx-train-title [model]
  (let [train (get-in model [:detail :selected-train])
        name (get train :train/name (msg/t :train/default-name))
        progress (:train/progress train)]
    (msg/t :train/title
           {:name name
            :progress (if progress
                        (str " (" (:merged progress 0) "/" (:total progress 0) ")")
                        "")})))

(defn ^{:stratum 0} ctx-evidence-title [model]
  (let [wf-id (get-in model [:detail :workflow-id])
        wf-name (some #(when (= (:id %) wf-id) (:name %))
                      (:workflows model))]
    (or wf-name (msg/t :evidence/title))))

(defn ^{:stratum 0} ctx-artifact-title [model]
  (let [wf-id (get-in model [:detail :workflow-id])
        wf-name (some #(when (= (:id %) wf-id) (:name %))
                      (:workflows model))]
    (or wf-name (msg/t :artifact/title))))

(defn ^{:stratum 0} ctx-artifact-box-title [model]
  (let [artifacts (get-in model [:detail :artifacts] [])]
    (msg/t :artifact/box-title {:count (count artifacts)})))

(defn ^{:stratum 0} ctx-workflow-detail-title [model]
  (let [wf-id (get-in model [:detail :workflow-id])
        wf (some #(when (= (:id %) wf-id) %) (:workflows model []))
        phase (get-in model [:detail :current-phase])]
    (msg/t :workflow/detail-title
           {:name (or (:name wf) (some-> wf-id str (subs 0 8)) (msg/t :workflow/default-name))
            :phase (if phase (str " │ " (name phase)) "")})))

(defn ^{:stratum 0} ctx-repo-manager-title [model]
  (let [idx (.indexOf ^java.util.List model/top-level-views :repo-manager)
        repos (get model :fleet-repos [])]
    (msg/t :repo/manager-title {:count (count repos) :index (inc idx)})))

(defn ^{:stratum 0} ctx-monitor-summary [model]
  (let [attn-count (count (supervisory/attention model))
        sub-status (get model :subscription/status :connected)]
    (msg/t :monitor/summary
           {:count attn-count
            :status (case sub-status
                      :connected    (msg/t :monitor/sub-live)
                      :stale        (msg/t :monitor/sub-stale)
                      :disconnected (msg/t :monitor/sub-disconnected)
                      (name sub-status))})))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private compute-workflow-rows-memo
  "Memoized workflow row computation. Only recomputes when workflows or filter changes."
  (helpers/memoize-by compute-workflow-rows
                      (fn [m] [(:workflows m) (:filtered-indices m)])))

(defn ^{:stratum 1} project-pr-row
  "Project a single PR into a table row map.
   Includes :<key>-fg entries for per-cell status coloring.
   agent-risk-map is {[repo num] {:level kw :reason str}} from fleet triage."
  [pr agent-risk-map]
  (let [{:keys [readiness risk policy recommend]} (helpers/resolve-enrichment pr)
        r-state   (get readiness :readiness/state :unknown)
        risk-lvl  (get risk :risk/level :unevaluated)
        pol-pass? (:evaluation/passed? policy)
        pr-id     [(:pr/repo pr) (:pr/number pr)]
        agent-r   (get agent-risk-map pr-id)
        ;; Use agent risk when available, fall back to mechanical
        display-risk (if agent-r (:level agent-r) risk-lvl)
        ;; Fold GitHub PR state into the readiness indicator when it adds info.
        ;; The readiness indicator already covers: merged, closed, draft, ci-failing,
        ;; merge-ready, needs-review, changes-requested, behind-main, conflicts, policy-fail.
        ;; GitHub states that add new info: :approved, :reviewing.
        pr-status (:pr/status pr)
        status-str (str (helpers/readiness-indicator r-state)
                        (case pr-status
                          :approved  " ✓"
                          :reviewing " ⊙"
                          ""))]
    {:_id pr-id
     :repo (str (get pr :pr/repo "")
                (when (:pr/workflow-id pr) " [mf]"))
     :number (str "#" (:pr/number pr))
     :title (get pr :pr/title "")
     :status status-str
     :status-fg (trees/readiness-state-color r-state)
     :ready (let [adds (get pr :pr/additions 0)
                  dels (get pr :pr/deletions 0)]
              (if (and (zero? adds) (zero? dels))
                "—"
                (str "+" adds "/-" dels)))
     :ready-fg (let [total (+ (get pr :pr/additions 0) (get pr :pr/deletions 0))
                     {:keys [red yellow green]} size-display-config]
                 (cond
                   (> total red)    palette/status-fail
                   (> total yellow) palette/status-warning
                   (> total green)  nil
                   :else            palette/status-pass))
     :risk (helpers/risk-label display-risk)
     :risk-fg (trees/risk-level-color display-risk)
     :policy (helpers/policy-label policy)
     :policy-fg (case pol-pass? true trees/status-pass false trees/status-fail nil)
     :recommend (:label recommend)
     :recommend-fg (trees/recommend-action-color (:action recommend))}))

(defn ^{:stratum 1} project-repo-list
  "Project repo manager data for the table widget."
  [model]
  (let [source (get model :repo-manager-source :fleet)
        fleet-vec (vec (get model :fleet-repos []))
        fleet-set (set fleet-vec)
        browse-repos (get model :browse-repos [])
        loading? (get model :browse-repos-loading? false)]
    (if (= source :browse)
      (if (and loading? (empty? browse-repos))
        ;; Loading: show spinner row with a fun saying
        [{:_id :loading :name (msg/t :repo/loading-row {:saying (browse-loading-message)})
          :source "" :pr-count "" :status (msg/t :repo/status-loading)}]
        ;; Browse mode: show remote repos with fleet membership
        (mapv (fn [repo]
                {:_id repo
                 :name repo
                 :source (if (contains? fleet-set repo)
                           (msg/t :repo/source-fleet)
                           (msg/t :repo/source-remote))
                 :pr-count ""
                 :status (if (contains? fleet-set repo)
                           (msg/t :repo/status-added)
                           (msg/t :repo/status-available))})
              browse-repos))
      ;; Fleet mode: show configured repos (preserve vector order for selection)
      (mapv (fn [repo]
              {:_id repo
               :name repo
               :source (msg/t :repo/source-fleet)
               :pr-count (str (count (filter #(= repo (:pr/repo %))
                                             (:pr-items model []))))
               :status (msg/t :repo/status-active)})
            fleet-vec))))

(defn ^{:stratum 1} project-monitor-attention
  "Project attention items as tree nodes for the attention zone."
  [model]
  (let [items (supervisory/attention model)]
    (if (empty? items)
      [(trees/tree-node (msg/t :monitor/no-attention) 0 false trees/status-info)]
      (mapv (fn [item]
              (trees/tree-node
               (str (case (:attention/severity item)
                      :critical (msg/t :monitor/severity-critical)
                      :warning  (msg/t :monitor/severity-warning)
                      :info     (msg/t :monitor/severity-info)
                      "  ")
                    (:attention/summary item))
               0 false (severity->color (:attention/severity item))))
            items))))

(defn ^{:stratum 1} project-monitor-ticker
  "Project workflow ticker rows as tree nodes for the workflows zone."
  [model]
  (let [rows (supervisory/workflow-ticker model)]
    (if (empty? rows)
      [(trees/tree-node (msg/t :monitor/no-workflows) 0 false trees/status-info)]
      (vec (mapcat (fn [row]
                     (let [[glyph color] (status->glyph-color (:status row))
                           k             (get row :key "")
                           key-str       (if (> (count k) 12) (subs k 0 12) k)
                           label         (str glyph " " key-str "  "
                                              (when-let [ph (:phase row)] (str ph "  "))
                                              (get row :duration ""))
                           main-node     (trees/tree-node label 0 false color)
                           msg           (:agent-msg row)]
                       (if (and msg (not (str/blank? msg)))
                         [main-node (trees/tree-node (str "   " msg) 1)]
                         [main-node])))
                   rows)))))

(def ^{:stratum 1} contexts
  "Registry of context functions: keyword -> (model -> string).
   Memoized by input signals — only recompute when relevant data changes."
  {:ctx/workflow-count         (helpers/memoize-by ctx-workflow-count
                                                   (fn [m] [(:workflows m) (:last-updated m)]))
   :ctx/pr-fleet-summary       (helpers/memoize-by ctx-pr-fleet-summary
                                                   (fn [m] [(:pr-items m) (:pr-filter-state m)]))
   :ctx/pr-detail-title        (helpers/memoize-by ctx-pr-detail-title
                                                   (fn [m] (get-in m [:detail :selected-pr])))
   :ctx/train-title            (helpers/memoize-by ctx-train-title
                                                   (fn [m] (get-in m [:detail :selected-train])))
   :ctx/evidence-title         (helpers/memoize-by ctx-evidence-title
                                                   (fn [m] [(:detail m) (:workflows m)]))
   :ctx/artifact-title         (helpers/memoize-by ctx-artifact-title
                                                   (fn [m] [(:detail m) (:workflows m)]))
   :ctx/artifact-box-title     (helpers/memoize-by ctx-artifact-box-title
                                                   (fn [m] (get-in m [:detail :artifacts])))
   :ctx/repo-manager-title     (helpers/memoize-by ctx-repo-manager-title
                                                   (fn [m] (:fleet-repos m)))
   :ctx/workflow-detail-title  (helpers/memoize-by ctx-workflow-detail-title
                                                   (fn [m] [(:detail m) (:workflows m)]))
   :ctx/monitor-summary        (helpers/memoize-by ctx-monitor-summary
                                                   (fn [m] [(:workflows m) (:pr-items m) (:attention-items m)
                                                            (:subscription/status m)]))})

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} project-workflows
  "Project workflow list for the table widget.
   Data rows are memoized — only recomputed when workflows/filter change.
   Selection mapping is cheap and computed fresh."
  [model]
  (let [rows (compute-workflow-rows-memo model)
        mapped (map-selected-to-visual rows (:selected-idx model))]
    (with-meta rows {:mapped-selected mapped})))

(defn ^{:stratum 2} project-pr-items
  "Project PR items for the fleet table widget.
   Respects :filtered-indices from search/filter modes."
  [model]
  (let [prs (:pr-items model [])
        agent-risk (get model :agent-risk {})
        filtered (if-let [fi (:filtered-indices model)]
                   (vec (keep-indexed (fn [i pr] (when (contains? fi i) pr)) prs))
                   prs)]
    (mapv #(project-pr-row % agent-risk) filtered)))

(defn ^{:stratum 2} get-context
  "Look up a context function by keyword. Returns a constant fn if not found."
  [kw]
  (get contexts kw (fn [_] "")))

;------------------------------------------------------------------------------ Layer 3

;; Projection registry
(def ^{:stratum 3} projections
  "Registry of data projection functions: keyword -> (model -> data).
   Projections are memoized by their input signals — they only recompute
   when the model keys they depend on actually change (re-frame style)."
  {:project/workflows      project-workflows ;; already memoized internally
   :project/pr-items       (helpers/memoize-by project-pr-items
                                               (fn [m] [(:pr-items m) (:filtered-indices m) (:agent-risk m)]))
   :project/pr-summary     (helpers/memoize-by trees/project-pr-summary
                                               (fn [m] [(get-in m [:detail :selected-pr]) (:workflows m)]))
   :project/readiness-tree (helpers/memoize-by trees/project-readiness-tree
                                               (fn [m] (get-in m [:detail :selected-pr])))
   :project/risk-tree      (helpers/memoize-by trees/project-risk-tree
                                               (fn [m] [(get-in m [:detail :selected-pr])
                                                        (:agent-risk m)]))
   :project/gate-list      (helpers/memoize-by trees/project-gate-list
                                               (fn [m] (get-in m [:detail :selected-pr])))
   :project/train-prs      (helpers/memoize-by project-train-prs
                                               (fn [m] (get-in m [:detail :selected-train])))
   :project/evidence-tree  (helpers/memoize-by trees/project-evidence-tree
                                               (fn [m] [(:detail m) (:workflows m)]))
   :project/artifacts      (helpers/memoize-by project-artifacts
                                               (fn [m] (get-in m [:detail :artifacts])))
   :project/kanban-columns (helpers/memoize-by project-kanban-columns
                                               (fn [m] (:workflows m)))
   :project/repo-list      (let [cached (helpers/memoize-by project-repo-list
                                                            (fn [m] [(:repo-manager-source m)
                                                                     (:fleet-repos m)
                                                                     (:browse-repos m)
                                                                     (:pr-items m)]))]
                             (fn [m]
                               ;; Bypass cache during loading so sayings rotate
                               (if (:browse-repos-loading? m)
                                 (project-repo-list m)
                                 (cached m))))
   :project/phase-tree     (helpers/memoize-by trees/project-phase-tree
                                               (fn [m] [(:detail m) (:workflows m)]))
   :project/agent-output   (helpers/memoize-by project-agent-output
                                               (fn [m] (:detail m)))
   :project/chat-messages  (let [cached (helpers/memoize-by trees/project-chat-messages
                                                            (fn [m] [(:chat m) (:chat-active-key m) (:_panel-cols m)]))]
                             (fn [m]
                               ;; Bypass cache while pending so spinner/elapsed updates
                               (if (get-in m [:chat :pending?])
                                 (trees/project-chat-messages m)
                                 (cached m))))

   ;; Monitor zone projections (N5-delta §5)
   :project/monitor-attention     (helpers/memoize-by project-monitor-attention
                                                      (fn [m] [(:workflows m) (:pr-items m) (:attention-items m)]))
   :project/monitor-ticker        (helpers/memoize-by project-monitor-ticker
                                                      (fn [m] (:workflows m)))
   :project/monitor-pr-train      (helpers/memoize-by project-monitor-pr-train
                                                      (fn [m] [(:pr-items m) (:trains m) (:active-train-id m)]))
   :project/monitor-policy-health (helpers/memoize-by project-monitor-policy-health
                                                      (fn [m] [(:pr-items m) (:policy-evaluations m) (:waivers m)]))})

;------------------------------------------------------------------------------ Layer 4

(defn ^{:stratum 4} get-projection
  "Look up a projection function by keyword. Returns identity fn if not found."
  [kw]
  (get projections kw (fn [_] [])))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (keys projections)
  (keys contexts)
  :leave-this-here)
