;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.resource-cleanup.structured-failure-integration-test
  (:require [ai.miniforge.resource-cleanup.interface :as cleanup]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [try+ throw+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} structured-failure []
  (try+ (throw+ {:fixture/failure true})
        (catch Object _ (:throwable &throw-context))))

(defn- ^{:stratum 0} fail! [failure] (cleanup/propagate! failure))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1 :integration true} structured-wrapper-identity-survives-cleanup
  (doseq [structured-primary? [true false]]
    (let [wrapper (structured-failure)
          other (java.io.IOException.)
          [primary secondary] (if structured-primary? [wrapper other] [other wrapper])
          result (try+ (cleanup/finish! (partial fail! primary) (partial fail! secondary))
                       (catch Object _ (:throwable &throw-context)))]
      (is (identical? primary result))
      (is (= [secondary] (vec (.getSuppressed ^Throwable result)))))))

(comment ::real-structured-exceptions-across-the-cleanup-boundary)
