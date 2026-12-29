;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.host-restore-test
  (:require [ai.miniforge.workflow.run-owner-lock :as owner]
            [ai.miniforge.workflow.runner :as runner]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} refused! [workflow input opts]
  (let [calls (atom [])
        record! (fn [effect] (fn [& _] (swap! calls conj effect)))
        options (assoc opts :on-run-owned (record! :owned) :force true)]
    (with-redefs-fn {#'owner/physical-root (record! :resolve)
                     #'owner/with-run-owner (record! :claim)
                     #'ai.miniforge.workflow.runner/acquire-environment (record! :acquire)}
      #(is (= :unauthorized
              (try+ (runner/run-pipeline workflow input options)
                    :started
                    (catch map? a (:anomaly/type a))))))
    (is (empty? @calls))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} host-refuses-inconsistent-or-unknown-restores
  (doseq [snapshot [{} false {:execution/mode nil} {:execution/mode :other}
                    {:execution/mode :governed}
                    {:execution/mode :local :execution-mode :governed}
                    {:execution/mode :local :execution/opts {:execution-mode :governed}}]
          results [{} {:resume-phase-results {}}]]
    (let [opts (assoc results :resume-machine-snapshot snapshot)]
      (refused! {} {} opts)
      (is (= :unauthorized (:anomaly/type (runner/build-initial-context {} {} opts))))))
  (doseq [mode [:governed nil :other]]
    (refused! {} {} {:resume-machine-snapshot {:execution/mode :local} :execution-mode mode}))
  (refused! {} {} {:resume-machine-snapshot {:execution/mode :governed}
                   :execution-mode :governed :executor ::capsule :environment-id "test"}))

(deftest ^{:stratum 1} controller-markers-do-not-require-a-complete-receipt
  (doseq [marker [{:workflow/identity-digest nil} {:workflow/attempt-id nil}
                  {:authority/fence-generation nil} {:record/binding nil}
                  {:checkpoint/format-version 2} {:resume/requires-controller? true}
                  {:checkpoint/generation nil} {:checkpoint/digests nil}]]
    (refused! marker {} {})
    (refused! {} marker {})
    (refused! {} {} marker)
    (doseq [history [{:manifest marker} {:checkpoint-manifest marker}
                     {:resume-workspace marker} {:workspace-checkpoint marker}
                     {:resume-phase-results {:build marker}}]
            opts [history {:resume-machine-snapshot {:execution/mode :local :execution/opts history}
                           :resume-phase-results {}}]]
      (refused! {} {} opts)
      (is (= :unauthorized (:anomaly/type (runner/build-initial-context {} {} opts)))))
    (doseq [snapshot [marker {:execution/opts marker} {:execution/input marker}]]
      (let [opts {:resume-machine-snapshot (assoc snapshot :execution/mode :local)
                  :resume-phase-results {}}]
        (refused! {} {} opts)
        (is (= :unauthorized (:anomaly/type (runner/build-initial-context {} {} opts))))))))

(comment ::legacy-host)
