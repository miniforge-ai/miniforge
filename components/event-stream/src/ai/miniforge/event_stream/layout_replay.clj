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

(defn- ^{:stratum 0} entry [^File candidate uuid?]
  (let [root (.getParentFile candidate)
        name (.getName candidate)]
    (if-let [names (.list root)]
      (let [matches (take 2 (filter #(if uuid? (.equalsIgnoreCase name %) (= name %)) names))]
        (cond
          (second matches) ::unavailable
          (first matches) (File. root ^String (first matches))))
      ;; A missing root is empty. Do not skip an inaccessible root or a broken link.
      (when-not (Files/notExists (.toPath root) (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))
        ::unavailable))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} locate [paths canonical]
  (some (fn [path]
          (when-let [dir (entry path (uuid? canonical))]
            [path (if (= ::unavailable dir) [] (snapshot dir canonical))]))
        paths))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} read-events
  "Only confirmed absence permits fallback. Retry higher-priority paths once
   in case the writer moved the run to archived during lookup or decoding."
  [base id]
  (try+
    (let [canonical (layout/as-uuid id)
          paths (reader/workflow-event-paths base id)
          [before events] (locate paths canonical)
          higher (take-while #(not= before %) paths)]
      (or (second (locate higher canonical)) events))
    (catch SecurityException _ [])))

(comment ::workflow-snapshot)
