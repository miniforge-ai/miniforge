;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.local-store-fixtures
  (:require [ai.miniforge.file-durability.boundary :as boundary]
            [ai.miniforge.file-durability.boundary.local-store :as store]
            [ai.miniforge.file-durability.boundary.mac-store :as mac]
            [ai.miniforge.file-durability.interface :as durability]
            [babashka.fs :as fs]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private root-name
  "Observe one prepared child rather than treating temporary-directory ancestry as authority."
  "candidate-root")

(def ^{:stratum 0} retained-name
  "Keep the observed inode alive during deliberate pathname replacement."
  "retained-root")

(def ^{:stratum 0} alias-name
  "A symbolic alias cannot nominate the canonical root."
  "root-alias")

(def ^{:stratum 0} unsafe-permissions
  "The substituted fixture must not inherit admission from the previously protected inode."
  "rwxrwxrwx")

(def ^{:stratum 0} profile
  "The observer registry admits a profile only on its native operating system."
  (if (= "Mac OS X" (System/getProperty "os.name")) :macos-apfs-internal :linux-block-posix))

(defn ^{:stratum 0} refuse-io! [& _] (throw (AssertionError.)))

(defn ^{:stratum 0} native-macos-observation [root] (mac/observe (fs/path root)))

(defn ^{:stratum 0} evidence-for [selected _root] {:storage/backend selected})

(defn ^{:stratum 0} observe! [selected root]
  (boundary/call-with-exception-handling :observe-local-store root
                                         (partial store/observe selected root) identity))

(defn ^{:stratum 0} observers [observe]
  (update-vals store/observers (constantly observe)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} evidence [root] (evidence-for profile root))

(defn ^{:stratum 1} count-observation! [calls selected root]
  (swap! calls inc)
  (evidence-for selected root))

(defn ^{:stratum 1} prepared! [parent]
  (fs/file (durability/prepare-protected-directory! (fs/file parent root-name))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} counted-observers [calls]
  (into {} (map (fn [[selection _observe]]
                  [selection (partial count-observation! calls (first selection))])
                store/observers)))

(defn ^{:stratum 2} replace! [retained root]
  (fs/move root retained)
  (durability/prepare-protected-directory! (fs/file root))
  (evidence root))

(comment (observers evidence))
