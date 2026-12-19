;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.recovery-delivery
  "Join the actual registration and its guard reply, in either order."
  (:require [ai.miniforge.phase-opsv.run-control-cleanup :as cleanup]
            [ai.miniforge.phase-opsv.run-control-state :as state]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} record! [{:keys [receipt run now]} side id]
  ;; Only the second participant sees both keys. Never perform I/O inside swap!.
  (let [{:keys [issued received] :as pair} (swap! receipt assoc side id)
        pending (:recovery-grants run)]
    (when (and issued (contains? pair :received))
      (if (= issued received)
        (swap! pending dissoc issued)
        (do (swap! pending assoc issued :abandoned)
            (cleanup/revoke-recovery! run issued now))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} register! [{:keys [run] :as delivery} issued operation]
  (let [id (:grant/id issued)]
    (swap! (:recovery-grants run) assoc id :pending)
    (try (operation)
         (finally (record! delivery :issued id)))))

(defn ^{:stratum 1} receive! [handle now guarded!]
  (let [delivery {:receipt (atom {}) :run (state/record handle) :now now}
        reply (volatile! nil)]
    (try (vreset! reply (guarded! delivery))
         (finally (record! delivery :received (:grant/id @reply))))))

(comment ::a-lost-reply-never-transfers-the-grant)
