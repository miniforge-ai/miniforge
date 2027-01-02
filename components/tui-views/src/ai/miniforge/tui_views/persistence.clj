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
(ns ai.miniforge.tui-views.persistence
  "Build workflow rows and detail snapshots from persisted events.
   The same detail projection is used when applying live events."
  (:require
   [ai.miniforge.tui-views.messages :as msg]
   [ai.miniforge.tui-views.model :as model]
   [ai.miniforge.tui-views.persistence.artifacts :as artifacts]
   [ai.miniforge.tui-views.persistence.detail :as detail]
   [ai.miniforge.tui-views.persistence.files :as files]
   [ai.miniforge.tui-views.persistence.index :as index]
   [ai.miniforge.tui-views.persistence.summary :as summary]
   [ai.miniforge.tui-views.persistence.timeline :as timeline]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} workflow-started-event [workflow-id spec]
  {:event/type :workflow/started
   :workflow/id workflow-id
   :workflow/spec spec})

(defn ^{:stratum 0} phase-started-event [workflow-id phase]
  {:event/type :workflow/phase-started
   :workflow/id workflow-id
   :workflow/phase phase})

(defn ^{:stratum 0} phase-completed-event [workflow-id phase outcome artifacts duration-ms
                                           & [{:keys [tokens cost-usd]}]]
  (cond-> {:event/type :workflow/phase-completed
           :workflow/id workflow-id
           :workflow/phase phase
           :phase/outcome outcome
           :phase/artifacts artifacts
           :phase/duration-ms duration-ms}
    tokens (assoc :phase/tokens tokens)
    cost-usd (assoc :phase/cost-usd cost-usd)))

(defn ^{:stratum 0} agent-status-event [workflow-id agent-id status message]
  {:event/type :agent/status
   :workflow/id workflow-id
   :agent/id agent-id
   :status/type status
   :message message})

(defn ^{:stratum 0} agent-chunk-event [workflow-id delta]
  {:event/type :agent/chunk
   :workflow/id workflow-id
   :chunk/delta delta})

(defn ^{:stratum 0} workflow-completed-event [workflow-id status duration-ms evidence-bundle-id
                                              & [{:keys [tokens cost-usd]}]]
  (cond-> {:event/type :workflow/completed
           :workflow/id workflow-id
           :workflow/status status
           :workflow/duration-ms duration-ms
           :workflow/evidence-bundle-id evidence-bundle-id}
    tokens (assoc :workflow/tokens tokens)
    cost-usd (assoc :workflow/cost-usd cost-usd)))

(defn ^{:stratum 0} workflow-failed-event [workflow-id error]
  {:event/type :workflow/failed
   :workflow/id workflow-id
   :workflow/failure-reason error
   :workflow/error-details {:message error}})

(defn ^{:stratum 0} gate-event [workflow-id gate passed? timestamp]
  {:event/type (if passed? :gate/passed :gate/failed)
   :workflow/id workflow-id
   :gate/id gate
   :event/timestamp timestamp})

(def ^{:stratum 0} normalize-artifact artifacts/normalize-artifact)

(def ^{:stratum 0} empty-detail detail/empty-detail)

(def ^{:stratum 0} apply-detail-event detail/apply-detail-event)

(def ^{:stratum 0} detail-from-events detail/detail-from-events)

(def ^{:stratum 0} safe-read-edn files/safe-read-edn)

(def ^{:stratum 0} read-events files/read-events)

(def ^{:stratum 0} read-index files/read-index)

(def ^{:stratum 0} write-index! files/write-index!)

(def ^{:stratum 0} update-index! index/update-index!)

(def ^{:stratum 0} archive-workflows! index/archive-workflows!)

(def ^{:stratum 0} derive-status summary/derive-status)

(def ^{:stratum 0} workflow-name timeline/workflow-name)

(defn ^{:stratum 0} event-file->workflow
  "Convert a single event file into a workflow summary map for the model.
   Returns nil if the file cannot be read or parsed."
  [file]
  (try
    (let [events (files/read-events file)
          workflow-id (timeline/workflow-id-from-events events)]
      (when (and workflow-id
                 (seq events)
                 (timeline/top-level-workflow-events? events))
        (let [detail     (detail/detail-from-events workflow-id events)
              start      (timeline/workflow-start-event events)
              started-at (or (:event/timestamp start)
                             (:event/timestamp (first events)))
              workflow   (model/make-workflow
                          {:id         workflow-id
                           :name       (timeline/workflow-name workflow-id events)
                           :status     (summary/derive-status events file)
                           :phase      (timeline/derive-phase events)
                           :progress   (summary/derive-progress events)
                           :started-at started-at})]
          (assoc workflow
                 :agents (:agents detail)
                 :gate-results (get-in detail [:evidence :validation :results] [])
                 :duration-ms (:duration-ms detail)
                 :error (:error detail)
                 :detail-snapshot detail))))
    (catch Exception _ nil)))

(defn ^{:stratum 0} load-workflow-detail
  "Load the reconstructed detail snapshot for a single workflow from disk."
  [workflow-id & [{:keys [dir]}]]
  (let [file (files/workflow-events-file workflow-id {:dir dir})]
    (when (.exists file)
      (let [events (files/read-events file)]
        (when (seq events)
          (detail/detail-from-events workflow-id events))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} load-workflows
  "Scan the events directory and load workflow summaries.

   Uses a two-pass approach for performance at scale (10K+ files):
   1. Fast pre-filter: read first few lines to find named workflows
   2. Full parse: only for files that pass the pre-filter

   Options:
   - :limit    - Maximum number of workflows to load (default 100, most recent first)
   - :dir      - Override events directory (for testing)

   Returns: Vector of workflow summary maps sorted by started-at (newest first)."
  [& [{:keys [limit dir] :or {limit 100}}]]
  (let [events-directory (or dir (files/events-dir))]
    (if (and (.exists events-directory) (.isDirectory events-directory))
      (let [edn-files (->> (.listFiles events-directory)
                           (filter #(.endsWith (.getName ^java.io.File %) ".edn"))
                           ;; Sort by modification time, newest first
                           (sort-by #(- (.lastModified ^java.io.File %)))
                           ;; Fast pre-filter: read first few lines to find named workflows
                           ;; This is lazy — stops once we have enough hits
                           (filter files/quick-named-workflow?)
                           (take limit))]
        (->> edn-files
             (pmap event-file->workflow)
             (filter some?)
             (sort-by :started-at #(compare %2 %1))
             vec))
      [])))

(defn ^{:stratum 1} load-workflows-indexed
  "Load workflows using the index for speed.

   Strategy:
   1. Read index from disk (instant)
   2. Scan events dir for files newer than the index
   3. Parse only new/changed files
   4. Merge with index entries
   5. Write updated index

   Returns vector of workflow summary maps sorted by started-at (newest first)."
  [& [{:keys [limit dir] :or {limit 100} :as opts}]]
  (let [events-directory (or dir (files/events-dir))
        idx-file (files/index-file opts)
        idx-mtime (if (.exists idx-file) (.lastModified idx-file) 0)
        existing-index (files/read-index opts)]
    (if (and (.exists events-directory) (.isDirectory events-directory))
      (let [all-edn (->> (.listFiles events-directory)
                         (filter #(and (.endsWith (.getName ^java.io.File %) ".edn")
                                       (not= (.getName ^java.io.File %) "index.edn"))))
            ;; Files newer than the index need re-parsing
            new-files (->> all-edn
                           (filter #(> (.lastModified ^java.io.File %) idx-mtime))
                           (filter files/quick-named-workflow?))
            ;; Parse only new files
            new-workflows (->> new-files
                               (pmap event-file->workflow)
                               (filter some?))
            ;; Merge: new workflows override index entries
            merged-index (index/merge-workflows existing-index new-workflows)
            ;; Build full workflow list from merged index
            all-workflows (->> (vals merged-index)
                               (sort-by :started-at #(compare %2 %1))
                               (take limit)
                               vec)]
        ;; Write updated index in background
        (future (try (files/write-index! merged-index opts) (catch Exception _ nil)))
        ;; Return workflow maps (index entries are already the right shape)
        (mapv model/make-workflow all-workflows))
      [])))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} load-workflows-into-model
  "Load persisted workflows and merge them into the given model.

   Uses the indexed loader for fast startup when an index exists,
   falling back to full scan on first run.

   Arguments:
   - model - The initial TUI model from model/init-model
   - opts  - Options passed to load-workflows

   Returns: Updated model with :workflows populated and :last-updated set."
  [model & [opts]]
  (let [idx-file (files/index-file opts)
        workflows (if (.exists idx-file)
                    (load-workflows-indexed opts)
                    (let [wfs (load-workflows opts)]
                      ;; First run: build the index
                      (future (try (index/update-index! wfs opts) (catch Exception _ nil)))
                      wfs))]
    (if (seq workflows)
      (-> model
          (assoc :workflows workflows)
          (assoc :last-updated (java.util.Date.))
          (assoc :flash-message (msg/t :flash/workflows-loaded {:count (count workflows)})))
      model)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Load workflows
  (def wfs (load-workflows {:limit 20}))
  (count wfs)
  (first wfs)

  ;; Load into model
  (def m (load-workflows-into-model (model/init-model)))
  (count (:workflows m))
  (:flash-message m)

  :leave-this-here)
