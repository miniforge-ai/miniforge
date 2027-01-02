;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.native-publication-cleanup-integration-test
  (:require [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.artifact.publication-boundary :as publication]
            [ai.miniforge.artifact.publication-files :as files]
            [ai.miniforge.file-durability.boundary :as durability]
            [ai.miniforge.file-durability.io :as disk]
            [ai.miniforge.phase-opsv.artifact-confirmation :as confirmation]
            [ai.miniforge.phase-opsv.boundary.native-report-publication :as native]
            [ai.miniforge.phase-opsv.kubernetes-load-quiescence-material :as quiescence]
            [ai.miniforge.phase-opsv.prometheus-test-support :as wire]
            [ai.miniforge.resource-cleanup.interface :as cleanup]
            [babashka.fs :as fs]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} remove! [calls delete! temporary]
  (swap! calls conj (.isInterrupted (Thread/currentThread)))
  (delete! temporary))

(defn- ^{:stratum 0} cyclic-io []
  (let [failure (java.io.IOException.)
        other (Exception.)]
    (.initCause failure other)
    (.initCause other failure)
    failure))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} cyclic-storage-failure-does-not-block-release
  (let [failure (cyclic-io)
        fail! (fn [& _] (throw failure))
        released (atom 0)
        worker (future [(false? (publication/safe-path-with-exception-handling fail! ::path))
                        (:anomaly/type (publication/store-with-cleanup (random-uuid) fail! #(swap! released inc)))
                        (:anomaly/type (durability/call-with-exception-handling :publish ::path fail!))
                        (with-redefs [artifact/publish! fail!]
                          (:anomaly/type (confirmation/publish-native! {} {} {})))])
        observe! #(deref worker 5000 ::timeout)]
    (try+
      (is (= [true :unavailable :fault :unavailable]
             (cleanup/on-failure! observe! (constantly ::unexpected-failure))))
      (is (= 1 @released))
      (finally (future-cancel worker)))))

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
    (fs/with-temp-dir [dir {}]
      (check-write cause (str (fs/real-path dir))))))
