;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.event-stream.layout-replay
  "Read one workflow snapshot with the file tail's decoder and ordering."
  (:require [ai.miniforge.event-stream.layout-reader :as layout]
            [ai.miniforge.event-stream.reader :as reader]
            [slingshot.slingshot :refer [try+]])
  (:import [java.io File]
           [java.nio.file Files LinkOption]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} snapshot [dir id]
  (try+
    (let [[events tracking gaps] (layout/read-unread (layout/event-files dir)
                                                     {:watermark 0 :names {}})]
      (if (or (:pending? tracking) (seq gaps) (some #(not= id (:workflow/id %)) events))
        []
        events))
    (catch Exception _ [])))

(defn- ^{:stratum 0} locate [paths]
  ;; notExists is false on denied or indeterminate access. A failed listing then yields [].
  (let [options (into-array LinkOption [LinkOption/NOFOLLOW_LINKS])]
    (first (drop-while #(Files/notExists (.toPath ^File %) options) paths))))

(defn- ^{:stratum 0} candidates [base id canonical]
  (let [original (reader/workflow-event-paths base id)]
    (if (= (str id) (str canonical))
      original
      (interleave original (reader/workflow-event-paths base canonical)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} read-events
  "Only confirmed absence permits fallback. Retry higher-priority paths once
   in case the writer moved the run to archived during lookup or decoding."
  [base id]
  (try+
    (let [canonical (layout/as-uuid id)
          paths (candidates base id canonical)
          before (locate paths)
          events (when before (snapshot before canonical))]
      (if-let [newer (locate (take-while #(not= before %) paths))]
        (snapshot newer canonical)
        events))
    (catch SecurityException _ [])))

(comment ::workflow-snapshot)
