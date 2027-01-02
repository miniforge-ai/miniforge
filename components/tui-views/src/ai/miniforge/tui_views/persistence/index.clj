;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.tui-views.persistence.index
  "Build summary entries and archive workflows in the local index."
  (:require [ai.miniforge.tui-views.persistence.files :as files]
            [clojure.java.io :as io])
  (:import [java.nio.file Files StandardCopyOption]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} workflow->index-entry
  "Extract the indexable fields from a workflow summary map."
  [wf]
  {:id (:id wf)
   :name (:name wf)
   :status (:status wf)
   :phase (:phase wf)
   :progress (:progress wf)
   :started-at (:started-at wf)
   :duration-ms (:duration-ms wf)
   :error (:error wf)
   :gate-results (get wf :gate-results [])})

(defn- ^{:stratum 0} archive-single-workflow
  "Archive a single workflow by moving its event file and updating the index.
   Returns updated accumulator map with :archived count and :errors vector."
  [{:keys [archived errors]} wf-id events-directory arch-dir opts]
  (let [src (io/file events-directory (str wf-id ".edn"))
        dst (io/file arch-dir (str wf-id ".edn"))]
    (if (.exists src)
      (try
        ;; Files/move throws on failure (File/renameTo only returns false),
        ;; so a failed move lands in the catch and the index entry is kept.
        (Files/move (.toPath src) (.toPath dst)
                    (into-array StandardCopyOption [StandardCopyOption/REPLACE_EXISTING]))
        ;; Remove from index
        (let [idx (files/read-index opts)]
          (files/write-index! (dissoc idx wf-id) opts))
        {:archived (inc archived) :errors errors}
        (catch Exception e
          {:archived archived :errors (conj errors (str wf-id ": " (.getMessage e)))}))
      {:archived archived :errors errors})))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} merge-workflows
  "New workflow summaries supersede older entries."
  [entries workflows]
  (reduce (fn [idx wf] (assoc idx (:id wf) (workflow->index-entry wf))) entries workflows))

(defn ^{:stratum 1} archive-workflows!
  "Move event files for the given workflow IDs to the archive directory.
   Returns {:archived N :errors [...]}."
  [workflow-ids & [opts]]
  (let [arch-dir (files/archive-dir opts)
        events-directory (or (:dir opts) (files/events-dir))]
    (.mkdirs arch-dir)
    (reduce
     (fn [acc wf-id]
       (archive-single-workflow acc wf-id events-directory arch-dir opts))
     {:archived 0 :errors []}
     workflow-ids)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} update-index!
  "Update the index from the current set of loaded workflows.
   Merges new entries and updates changed ones."
  [workflows & [opts]]
  (let [existing (files/read-index opts)
        updated (merge-workflows existing workflows)]
    (files/write-index! updated opts)
    updated))

(comment :leave-this-here)
