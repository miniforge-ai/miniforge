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
(ns ai.miniforge.tui-views.update.navigation
  "Navigation helpers and view transitions.

   Pure functions for list navigation and view switching.
   Pane focus and selection live in update.pane."
  (:require
   [ai.miniforge.tui-views.effect :as effect]
   [ai.miniforge.tui-views.model :as model]
   [ai.miniforge.tui-views.transition :as transition]
   [ai.miniforge.tui-views.messages :as msg]
   [ai.miniforge.tui-views.update.chat :as chat]
   [ai.miniforge.tui-views.update.pane :as pane]
   [ai.miniforge.tui-views.update.workflow-context :as context]
   [ai.miniforge.tui-views.view.project.trees :as trees]))

;------------------------------------------------------------------------------ Layer 0

;; Navigation helpers
(defn ^{:stratum 0} list-count
  "Evidence uses projected rows, not the originating workflow filter."
  [{:keys [view filtered-indices] :as model}]
  (cond
    (= view :evidence) (count (trees/project-evidence-tree model))
    filtered-indices (count filtered-indices)
    :else (case view
            :workflow-list    (count (:workflows model))
            :artifact-browser (count (get-in model [:detail :artifacts]))
            :pr-fleet         (count (:pr-items model))
            :repo-manager     (count (model/repo-manager-items model))
            :train-view       (count (get-in model [:detail :selected-train :train/prs]))
            0)))

(defn ^{:stratum 0} raw-workflow-index
  "Map a cursor index to a raw workflow vector index via filtered-indices.
   Returns cursor index directly when no filter is active."
  [model idx]
  (if-let [fi (:filtered-indices model)]
    (nth (vec (sort fi)) idx nil)
    idx))

(defn ^{:stratum 0} scrollable-view?
  "Views where j/k scroll content rather than moving a list cursor."
  [view]
  (= :workflow-detail view))

(defn ^{:stratum 0} navigate-top [model]
  (if (pane/pane-detail-view? (:view model))
    (pane/pane-navigate-top model)
    (assoc model :selected-idx 0 :scroll-offset 0)))

;; View navigation
(defn ^{:stratum 0} visible-prs
  "Return the visible PR list, respecting any active filter."
  [model]
  (let [prs (:pr-items model)]
    (if-let [fi (:filtered-indices model)]
      (into [] (keep-indexed #(when (contains? fi %1) %2)) prs)
      prs)))

(defn ^{:stratum 0} enter-train-detail [model]
  (let [prs (get-in model [:detail :selected-train :train/prs])]
    (if-let [pr (get (vec prs) (:selected-idx model))]
      (-> model
          (assoc :view :pr-detail)
          (assoc-in [:detail :selected-pr] pr)
          (assoc-in [:detail :expanded-nodes] #{0})
          (pane/init-pane-state)
          (assoc :selected-idx 0 :selected-ids #{} :visual-anchor nil))
      model)))

(defn ^{:stratum 0} go-back [model]
  (let [clear {:selected-idx 0 :selected-ids #{} :visual-anchor nil
               :search-matches [] :search-match-idx nil :scroll-offset 0}]
    (case (:view model)
      ;; Detail views go back to their parent aggregate
      ;; Clear :detail :workflow-id so Tab stays at the aggregate tier
      :workflow-detail  (-> (merge model clear {:view :workflow-list})
                            (assoc-in [:detail :workflow-id] nil))
      :pr-detail        (-> (merge model clear {:view :pr-fleet})
                            (assoc-in [:detail :selected-pr] nil))
      :train-view       (-> (merge model clear {:view :pr-fleet})
                            (assoc-in [:detail :selected-train] nil))
      ;; Evidence / artifact-browser as detail sub-views → back to workflow-list
      ;; As top-level aggregates (no workflow-id) → no-op
      (:evidence :artifact-browser)
      (if (some? (get-in model [:detail :workflow-id]))
        (-> (merge model clear {:view :workflow-list})
            (assoc-in [:detail :workflow-id] nil))
        model)
      ;; Top-level aggregate views: no-op (use Tab to cycle)
      model)))

(defn ^{:stratum 0} switch-view [model view-key views]
  (if (some #{view-key} views)
    (assoc model :view view-key :selected-idx 0 :scroll-offset 0
           :selected-ids #{} :visual-anchor nil)
    model))

;; Action helpers
(defn ^{:stratum 0} refresh [model]
  (assoc model
         :flash-message (msg/t :flash/refreshed)
         :last-updated (java.util.Date.)))

(defn ^{:stratum 0} toggle-help [model]
  (update model :help-visible? not))

(defn ^{:stratum 0} toggle-expand [model]
  (let [idx (:selected-idx model)]
    (update-in model [:detail :expanded-nodes]
               (fn [nodes]
                 (let [nodes (or nodes #{})]
                   (if (contains? nodes idx)
                     (disj nodes idx)
                     (conj nodes idx)))))))

(defn ^{:stratum 0} cycle-pane
  "Cycle Tab focus between panes in multi-pane views. Delegates to pane ns."
  [model]
  (pane/cycle-pane model))

;; Detail screen navigation — sibling items + sub-view cycling
(def ^{:stratum 0} workflow-subviews context/workflow-subviews)

(def ^{:stratum 0} in-detail-subview? context/in-detail-subview?)

(def ^{:stratum 0} workflow-detail-context context/workflow-detail-context)

(defn- ^{:stratum 0} adjacent-item [items selected key-fn step]
  (when-let [idx (first (keep-indexed #(when (= selected (key-fn %2)) %1) items))]
    (get items (step idx))))

(defn- ^{:stratum 0} switch-pr-detail
  "Switch the PR detail view to a different PR.
   Resets pane state, expanded nodes, and loads the correct chat thread.
   Triggers auto-analysis if the PR has no existing chat thread."
  [model pr]
  (let [pr-id  [(:pr/repo pr) (:pr/number pr)]
        base   (-> model
                   (assoc-in [:detail :selected-pr] pr)
                   (assoc-in [:detail :expanded-nodes] #{0})
                   (pane/init-pane-state)
                   (assoc :selected-idx 0))
        tk     (chat/chat-thread-key base)
        thread (get-in base [:chat-threads tk])
        fresh? (or (nil? thread) (empty? (:messages thread)))
        ;; Load existing thread into active :chat, or set up for auto-analysis
        base   (if fresh?
                 (-> base
                     (assoc-in [:chat :messages]
                               [{:role :user
                                 :content "Briefly analyze this PR: risk, readiness, and key concerns. Suggest 2-3 actions."
                                 :timestamp (java.util.Date.)}])
                     (assoc-in [:chat :pending?] true)
                     (assoc-in [:chat :pending-since] (System/currentTimeMillis))
                     (assoc-in [:chat :context] (chat/pr-detail-context base))
                     (assoc :chat-active-key tk))
                 (-> base
                     (assoc :chat (assoc thread :pending? false))
                     (assoc :chat-active-key tk)))
        effects (cond-> []
                  (nil? (:pr/policy pr))
                  (conj (effect/evaluate-policy pr-id pr))
                  fresh?
                  (conj (let [context (chat/pr-detail-context base)
                              auto-msg "Briefly analyze this PR: risk, readiness, and key concerns. Suggest 2-3 actions."
                              user-msg {:role :user :content auto-msg :timestamp (java.util.Date.)}]
                          (effect/chat-send context auto-msg [user-msg]))))]
    (cond-> base
      (seq effects)
      (assoc :side-effects effects))))

(defn ^{:stratum 0} cycle-top-level-view
  "Cycle Tab through top-level aggregate views.
   pr-fleet → workflow-list → evidence → artifact-browser → dag-kanban → repo-manager → pr-fleet.
   Clears detail context so Tab stays at the aggregate tier."
  [model]
  (let [current (:view model)
        views model/top-level-views
        idx (.indexOf views current)
        next-view (if (>= idx 0)
                    (get views (mod (inc idx) (count views)))
                    (first views))]
    (transition/switch-view model next-view)))

(defn ^{:stratum 0} cycle-top-level-view-reverse
  "Cycle Shift+Tab through top-level aggregate views in reverse.
   pr-fleet ← repo-manager ← dag-kanban ← artifact-browser ← evidence ← workflow-list ← pr-fleet.
   Clears detail context so Tab stays at the aggregate tier."
  [model]
  (let [current (:view model)
        views model/top-level-views
        n (count views)
        idx (.indexOf views current)
        prev-view (if (>= idx 0)
                    (get views (mod (+ idx (dec n)) n))
                    (last views))]
    (transition/switch-view model prev-view)))

(defn ^{:stratum 0} cycle-pane-reverse
  "Cycle Shift+Tab focus between panes in reverse. Delegates to pane ns."
  [model]
  (pane/cycle-pane-reverse model))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} navigate-up [model]
  (cond
    (scrollable-view? (:view model))
    (update model :scroll-offset #(max 0 (dec (or % 0))))

    (pane/pane-detail-view? (:view model))
    (pane/pane-navigate-up model)

    :else
    (update model :selected-idx #(max 0 (dec %)))))

(defn ^{:stratum 1} navigate-down [model]
  (cond
    (scrollable-view? (:view model))
    ;; scroll-offset upper bound is clamped at render time
    (update model :scroll-offset #(inc (or % 0)))

    (pane/pane-detail-view? (:view model))
    (pane/pane-navigate-down model)

    :else
    (let [max-idx (max 0 (dec (list-count model)))]
      (update model :selected-idx #(min max-idx (inc %))))))

(defn ^{:stratum 1} navigate-bottom [model]
  (if (pane/pane-detail-view? (:view model))
    (pane/pane-navigate-bottom model)
    (let [max-idx (max 0 (dec (list-count model)))]
      (assoc model :selected-idx max-idx))))

(defn ^{:stratum 1} enter-pr-detail [model]
  (if-let [pr (get (visible-prs model) (:selected-idx model))]
    (let [pr-id  [(:pr/repo pr) (:pr/number pr)]
          detail (-> model
                     (assoc :view :pr-detail)
                     (assoc-in [:detail :selected-pr] pr)
                     (assoc-in [:detail :expanded-nodes] #{0})
                     (pane/init-pane-state)
                     (assoc :selected-idx 0 :selected-ids #{} :visual-anchor nil))
          ;; Check if this PR already has a chat thread
          tk      (chat/chat-thread-key detail)
          thread  (get-in detail [:chat-threads tk])
          fresh?  (or (nil? thread) (empty? (:messages thread)))
          ;; Build side-effects: policy eval (if needed) + auto-analysis (if fresh)
          effects (cond-> []
                    (nil? (:pr/policy pr))
                    (conj (effect/evaluate-policy pr-id pr))
                    fresh?
                    (conj (let [context (chat/pr-detail-context detail)
                                auto-msg "Briefly analyze this PR: risk, readiness, and key concerns. Suggest 2-3 actions."
                                user-msg {:role :user :content auto-msg :timestamp (java.util.Date.)}]
                            (effect/chat-send context auto-msg [user-msg]))))]
      (cond-> detail
        ;; Set up chat state for auto-analysis
        fresh?
        (-> (assoc-in [:chat :messages]
                      [{:role :user :content "Briefly analyze this PR: risk, readiness, and key concerns. Suggest 2-3 actions."
                        :timestamp (java.util.Date.)}])
            (assoc-in [:chat :pending?] true)
            (assoc-in [:chat :pending-since] (System/currentTimeMillis))
            (assoc-in [:chat :context] (chat/pr-detail-context detail))
            (assoc :chat-active-key tk))
        ;; Fire side-effects
        (seq effects)
        (assoc :side-effects effects)))
    model))

;; Search match navigation
(defn ^{:stratum 1} next-search-match
  "Jump to the next search match. Wraps around.
   In scrollable views (workflow-detail): updates scroll-offset.
   In tree/table views (evidence): updates selected-idx.
   No-op when no matches active."
  [model]
  (let [matches (:search-matches model)
        idx (:search-match-idx model)]
    (if (or (empty? matches) (nil? idx))
      model
      (let [next-idx (mod (inc idx) (count matches))
            match (get matches next-idx)
            line-idx (:line-idx match 0)]
        (cond-> (assoc model :search-match-idx next-idx)
          (scrollable-view? (:view model))
          (assoc :scroll-offset line-idx)
          (not (scrollable-view? (:view model)))
          (assoc :selected-idx line-idx))))))

(defn ^{:stratum 1} prev-search-match
  "Jump to the previous search match. Wraps around."
  [model]
  (let [matches (:search-matches model)
        idx (:search-match-idx model)]
    (if (or (empty? matches) (nil? idx))
      model
      (let [prev-idx (mod (+ idx (dec (count matches))) (count matches))
            match (get matches prev-idx)
            line-idx (:line-idx match 0)]
        (cond-> (assoc model :search-match-idx prev-idx)
          (scrollable-view? (:view model))
          (assoc :scroll-offset line-idx)
          (not (scrollable-view? (:view model)))
          (assoc :selected-idx line-idx))))))

(defn ^{:stratum 1} cycle-detail-subview
  "Cycle Tab through sub-views for the same item.
   workflow-detail → evidence → artifact-browser → workflow-detail."
  [model]
  (let [current (:view model)
        idx (.indexOf workflow-subviews current)
        next-view (if (>= idx 0)
                    (get workflow-subviews (mod (inc idx) (count workflow-subviews)))
                    current)]
    (-> model
        (assoc :view next-view)
        (assoc :selected-idx 0)
        (assoc-in [:detail :expanded-nodes] #{}))))

(defn ^{:stratum 1} cycle-detail-subview-reverse
  "Cycle Shift+Tab through sub-views in reverse.
   workflow-detail ← evidence ← artifact-browser ← workflow-detail."
  [model]
  (let [current (:view model)
        n (count workflow-subviews)
        idx (.indexOf workflow-subviews current)
        prev-view (if (>= idx 0)
                    (get workflow-subviews (mod (+ idx (dec n)) n))
                    current)]
    (-> model
        (assoc :view prev-view)
        (assoc :selected-idx 0)
        (assoc-in [:detail :expanded-nodes] #{}))))

(defn ^{:stratum 1} enter-workflow-detail [model]
  (let [raw-idx (raw-workflow-index model (:selected-idx model))]
    (if-let [wf (when raw-idx (get (:workflows model) raw-idx))]
      (-> model
          (assoc :view :workflow-detail)
          (assoc :detail (workflow-detail-context wf))
          (assoc :selected-idx 0 :selected-ids #{} :visual-anchor nil
                 :scroll-offset nil :search-matches [] :search-match-idx nil)
          ;; Reload full detail from disk in background to fill in any
          ;; events missed by the live subscription
          (assoc :side-effect (effect/reload-workflow-detail (:id wf))))
      model)))

(defn ^{:stratum 1} current-level-views
  "Return views for the current abstraction level (max 10 keys per level).
   - Top-level aggregate: model/top-level-views
   - Workflow detail context: workflow sub-views
   - Multi-pane detail views: model/detail-views
   - Single-pane detail views (e.g. :train-view): top-level-views
     so that number keys escape back to the aggregate level."
  [model]
  (cond
    (in-detail-subview? model)
    workflow-subviews

    (and (some #{(:view model)} model/detail-views)
         (> (pane/pane-count (:view model)) 1))
    model/detail-views

    :else
    model/top-level-views))

(defn- ^{:stratum 1} navigate-sibling
  "Stay on the current item at either boundary. Siblings do not wrap."
  [{:keys [view detail workflows pr-items] :as model} step]
  (case view
    (:workflow-detail :evidence :artifact-browser)
    (if-let [wf (adjacent-item workflows (:workflow-id detail) :id step)]
      (assoc model :selected-idx 0
             :detail (assoc (workflow-detail-context wf) :expanded-nodes #{}))
      model)

    :pr-detail
    (if-let [pr (adjacent-item pr-items (:selected-pr detail) identity step)]
      (switch-pr-detail model pr)
      model)

    model))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} navigate-prev-item [model]
  (navigate-sibling model dec))

(defn ^{:stratum 2} navigate-next-item [model]
  (navigate-sibling model inc))

(defn ^{:stratum 2} enter-detail [model]
  (case (:view model)
    :workflow-list (enter-workflow-detail model)
    :pr-fleet      (enter-pr-detail model)
    :train-view    (enter-train-detail model)
    model))
