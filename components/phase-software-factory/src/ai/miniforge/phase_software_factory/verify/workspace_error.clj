;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-software-factory.verify.workspace-error
  "Read the workspace errors `poly test` prints when it refuses to run any
   test, for the summary of a run that failed outside any test."
  (:require [ai.miniforge.phase-software-factory.verify.output-config :as config]
            [ai.miniforge.phase-software-factory.verify.runner-tally :as runner-tally]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} listed
  "Each workspace error in `output`, without its colors, at most
   `config/max-workspace-errors`."
  [output]
  (into []
        (comp (keep #(second (re-find config/workspace-error-pattern %)))
              (take config/max-workspace-errors))
        (str/split-lines (runner-tally/plain-text output))))

(comment
  (listed "\u001b[31m  Error 107: \u001b[0mMissing components in the core project for these interfaces: parser"))
