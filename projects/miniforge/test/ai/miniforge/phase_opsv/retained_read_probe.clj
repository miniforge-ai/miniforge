;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.retained-read-probe
  (:require [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.artifact.interface.protocols.publication-storage :as port]
            [ai.miniforge.resource-cleanup.interface :as cleanup]
            [clojure.test :refer [is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} faulting-storage [failure]
  (reify port/PublicationStorage
    (create-record! [_ _ _] (throw (AssertionError.)))
    (read-record [_ _] (throw failure))
    (record-ids [_] (throw (AssertionError.)))))

(defn- ^{:stratum 0} intercept [original selected storage]
  (fn [directory id] (original (if (= selected id) storage directory) id)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} check! [selected read!]
  (is (uuid? selected))
  (doseq [cause [(Error.) (InterruptedException.)]]
    (let [storage (faulting-storage (java.io.IOException. ^Throwable cause))
          result (with-redefs [artifact/read-published (intercept artifact/read-published selected storage)]
                   (cleanup/on-failure! read! identity))
          interrupted? (Thread/interrupted)]
      (is (identical? cause result))
      (is (= (instance? InterruptedException cause) interrupted?)))))

(comment ::read-through-the-publication-boundary)
