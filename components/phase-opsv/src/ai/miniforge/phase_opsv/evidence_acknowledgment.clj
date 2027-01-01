;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.evidence-acknowledgment
  "The same assembly proof is required at publication and when reading a retained reference."
  (:require [ai.miniforge.phase-opsv.retained-preparation-schema :as schema]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} assembly? (m/validator schema/Assembly))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} matches? [assembly workflow-id bundle-id artifact-id]
  (and (assembly? assembly)
       (= workflow-id (:evidence-bundle/workflow-id assembly))
       (= bundle-id (:evidence-bundle/id assembly))
       (contains? (:opsv/artifact-refs assembly) artifact-id)))
