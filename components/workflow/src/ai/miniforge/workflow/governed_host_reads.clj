;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.governed-host-reads
  "The phases and gates that still read a change's files from the host
   worktree, or change them there. A governed run's agent CLI edits only
   the capsule's checkout (N11 §6.1), and nothing copies it back to the
   host worktree, which stays at the base. Each of these would judge, test
   or ship content the agent did not write, or do the run's work outside
   the capsule, so a governed run is refused before one runs."
  (:require [ai.miniforge.workflow.messages :as messages]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} host-reading-phases
  "Phases that read implement's files from the host worktree: verify runs
   its tests with the host path as the capsule's workdir, and review and
   release rehydrate implement's recorded files from the host. The
   compliance scanner's execute phase applies its fixes in the host
   worktree, commits there and opens pull requests from it."
  #{:verify :review :release :compliance-execute})

(def ^{:stratum 0} host-reading-gates
  "Gates that read a change's files on the host: the policy-pack gates
   rehydrate a paths-only artifact from the host worktree
   (`policy-pack.artifact/policy-artifact`), the stale-references gate runs
   its git there, and the format gate reads and rewrites files there."
  #{:policy-verify :policy-review :stale-references :format})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} refusal
  "The refusal of `interceptor`'s phase in `ctx`, as {:phase :gates
   :message}, or nil. A governed run's phase is refused when it is a
   `host-reading-phases` one or any of its configured gates (the ones
   `execution-transition/apply-gate-validation` runs) is a
   `host-reading-gates` one. nil for a local run."
  [interceptor ctx]
  (when (= :governed (get ctx :execution/mode))
    (let [phase (get-in interceptor [:config :phase] (:name interceptor))
          gates (filterv host-reading-gates (get-in interceptor [:config :gates] []))]
      (cond
        (contains? host-reading-phases phase)
        {:phase phase :gates gates
         :message (messages/t :governed/host-read-phase-refused {:phase (name phase)})}

        (seq gates)
        {:phase phase :gates gates
         :message (messages/t :governed/host-read-gates-refused
                              {:phase (str (some-> phase name)) :gates (str/join ", " (map name gates))})}))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (refusal {:config {:phase :release}} {:execution/mode :governed})
  :leave-this-here)
