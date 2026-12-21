;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.relative-publication-fixtures
  "Test-only process barrier after runtime startup, before the real publication probe."
  (:require [ai.miniforge.file-durability.anchored-probe-fixtures :as fixture]
            [ai.miniforge.file-durability.ancestry :as ancestry]
            [ai.miniforge.file-durability.boundary.descriptor-process :as descriptor]
            [ai.miniforge.file-durability.boundary.publication-probe :as publication]
            [ai.miniforge.resource-cleanup.interface :as cleanup]
            [babashka.fs :as fs]
            [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ready-token
  "The parent may substitute the pathname only after the runtime initialized its cwd."
  ":ready")

(def ^{:stratum 0} ^:private proceed-token
  "Only an explicit parent continuation permits the disposable publication proof."
  "continue")

(defn- ^{:stratum 0} read-ready [reader] (.readLine ^java.io.BufferedReader reader))

(defn- ^{:stratum 0} cancel-reader! [reader ready]
  (future-cancel ready)
  (.close ^java.io.Closeable reader))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} resume! [^Process child]
  (with-open [writer (io/writer (.getOutputStream child))]
    (.write writer (str proceed-token "\n"))
    (.flush writer)))

(defn- ^{:stratum 1} close! [root child reader ready]
  (cleanup/finish! (partial descriptor/release! root (:probe/exit-timeout-ms fixture/budget) child)
                   (partial cancel-reader! reader ready)))

(defn- ^{:stratum 1} completed? []
  (and (= proceed-token (read-line))
       (= :publication-verified
          (publication/check! (fs/path ".") ancestry/relative-publication!))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} call! [root operation]
  (let [child (fixture/relative-process! root)
        reader (io/reader (.getInputStream ^Process child))
        ready (future-call (partial read-ready reader))]
    (cleanup/finish! (partial operation child ready)
                     (partial close! root child reader ready))))

(defn ^{:stratum 2} -main [& _arguments]
  (println ready-token)
  (flush)
  (let [verified (completed?)]
    (shutdown-agents)
    (System/exit (if verified 0 1))))

(comment ready-token)
