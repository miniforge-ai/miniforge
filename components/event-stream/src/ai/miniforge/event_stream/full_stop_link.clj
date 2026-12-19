;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.event-stream.full-stop-link
  "Causal identity only. Publication validates the payload, not provider authority.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} request-keys
  [:org/id :workspace/id :repo/id :scope/type :workflow/id :action/id :action/type :action/target])

(defn ^{:stratum 0} outcome? [event]
  (and (= :control-action/executed (:event/type event)) (= :full-stop (:action/type event))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} matches? [scope event {parent :event prior :scope}]
  (and (= :control-action/requested (:event/type parent))
       (= scope prior [:workflow (:workflow/id event)])
       (= (:workflow/id event) (get-in event [:action/target :target-id]))
       (uuid? (:action/id event))
       (= (select-keys parent request-keys) (select-keys event request-keys))))

(comment ::request-before-outcome)
