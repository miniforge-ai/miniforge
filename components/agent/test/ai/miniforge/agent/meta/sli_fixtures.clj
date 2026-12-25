;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.agent.meta.sli-fixtures
  "Event factories shared by the sli-feed and sli-subscriber tests.

   Layer 0: workflow-event and gate-event")

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} workflow-event
  "An event of event-type for workflow-id; extra overrides any field."
  [event-type workflow-id & {:as extra}]
  (merge {:event/type event-type :event/timestamp (java.util.Date.)
          :workflow/id workflow-id}
         extra))

(defn ^{:stratum 0} gate-event
  "A gate evaluation of gate-id for workflow-id; extra overrides any field."
  [event-type workflow-id gate-id & {:as extra}]
  (merge {:event/type event-type :event/timestamp (java.util.Date.)
          :workflow/id workflow-id :gate/id gate-id}
         extra))

(comment ::sli-fixtures)
