;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.event-stream.layout-replay
  "Read one workflow snapshot with the file tail's decoder and ordering."
  (:require [ai.miniforge.event-stream.layout-reader :as layout]
            [ai.miniforge.event-stream.reader :as reader]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} snapshot [dir id]
  (try+
    (let [[events tracking gaps] (layout/read-unread (layout/event-files dir)
                                                     {:watermark 0 :names {}})]
      (if (or (:pending? tracking) (seq gaps) (some #(not= id (:workflow/id %)) events))
        []
        events))
    (catch Exception _ [])))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} read-events
  "Retry once if the run moves to archived during lookup or decoding.
   Only an absent directory permits fallback to an older store."
  [base id]
  (let [id (layout/as-uuid id)
        locate #(reader/workflow-events-dir base id)
        before (locate)
        events (when before (snapshot before id))
        after (locate)]
    (if (and after (not= before after)) (snapshot after id) events)))

(comment ::workflow-snapshot)
