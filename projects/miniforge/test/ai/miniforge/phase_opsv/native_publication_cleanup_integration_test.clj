;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.native-publication-cleanup-integration-test
  (:require [ai.miniforge.artifact.publication-files :as files]
            [ai.miniforge.artifact.publication-fixtures :as fixture]
            [ai.miniforge.file-durability.io :as disk]
            [ai.miniforge.phase-opsv.boundary.native-report-publication :as native]
            [ai.miniforge.phase-opsv.kubernetes-load-quiescence-material :as quiescence]
            [ai.miniforge.phase-opsv.prometheus-test-support :as wire]
            [babashka.fs :as fs]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} remove! [calls delete! temporary]
  (swap! calls conj (.isInterrupted (Thread/currentThread)))
  (delete! temporary))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-write [cause directory]
  (let [calls (atom [])
        ctx {:execution/id (random-uuid)
             :execution/input {:opsv/evidence-bundle-id (random-uuid)}
             :execution/opts {:opsv/artifact-directory directory}}
        fail! (fn [& _] (throw (java.io.IOException. cause)))
        execute! (partial native/publish! ctx quiescence/material {:observation :pending})
        [caught interrupted?] (with-redefs [disk/write-temporary-bytes! fail!
                                            files/delete-temporary! (partial remove! calls files/delete-temporary!)]
                                (wire/interrupted-result execute!))]
    (is (identical? cause caught))
    (is (= (instance? InterruptedException cause) interrupted?))
    (is (= [false] @calls))
    (is (empty? (fs/list-dir directory)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} native-write-failure-cleans-up-before-propagating
  (doseq [cause [(Error.) (InterruptedException.)]]
    (fixture/with-directory (partial check-write cause))))
