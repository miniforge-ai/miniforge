;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.boundary.anchored-probe-peer
  "Class-1 fixed proof process; relative paths stay on the descriptor-selected cwd."
  (:require [ai.miniforge.file-durability.anchored-probe-spec :as spec]
            [ai.miniforge.file-durability.ancestry :as ancestry]
            [ai.miniforge.file-durability.boundary.lock-probe :as locks]
            [ai.miniforge.file-durability.boundary.publication-probe :as publication]
            [ai.miniforge.file-durability.boundary.retained-profile :as profile]
            [ai.miniforge.file-durability.boundary.root-identity :as identity]
            [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [malli.core :as m]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} decode [arguments]
  (when (= 1 (count arguments)) (edn/read-string (first arguments))))

(defn- ^{:stratum 0} unresolved-cleanup? [thrown]
  (= :unresolved (get-in thrown [:anomaly/data :durability/cleanup])))

(defn- ^{:stratum 0} verified? [{:probe/keys [peer lock-limits] expected :probe/identity :as request}]
  (let [root (fs/path ".")
        native-peer (update peer :peer/executable io/file)]
    (and (= expected (identity/read-identity root))
         (or (not (contains? request :probe/storage-profile))
             (profile/verified? (:probe/storage-profile request) root))
         (= :publication-verified (publication/check! root ancestry/relative-publication!))
         (true? (locks/check! root native-peer lock-limits))
         (= expected (identity/read-identity root)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} status [arguments]
  ;; The lock probe throws its unreaped-peer anomaly as a map; only the exit status reaches the parent.
  (try+
    (let [request (decode arguments)]
      (if (and (m/validate spec/Request request) (verified? request)) 0 1))
    (catch unresolved-cleanup? _ spec/unresolved-cleanup-status)
    (catch Exception _ 1)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} -main [& arguments]
  (System/exit (status arguments)))

(comment (status []))
