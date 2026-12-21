;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.control-plane.capsule-identity-test
  (:require [ai.miniforge.control-plane.capsule-fixtures :as fixture]
            [ai.miniforge.control-plane.interface.capsule-identity :as capsule]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-only-a-signed-capsule-matches-the-pinned-run-attempt-and-placement
  (let [{:keys [host receipt live]} (fixture/scenario :k8s)
        signed (capsule/issue host receipt live)
        matches? #(capsule/matches? host % live)]
    (is (uuid? (:capsule/id signed)))
    (is (not (contains? signed :workdir)))
    (is (matches? signed))
    (is (capsule/matches? host signed (assoc-in live [:pod "metadata" "resourceVersion"] "22")))
    (doseq [bad [nil receipt (:environment-id receipt) (dissoc signed :record/binding)
                 (assoc signed :pod-uid "other") (assoc signed :admin true)
                 (assoc-in signed [:record/binding :binding/signature] "invalid")]]
      (is (false? (matches? bad))))
    (doseq [other [(assoc host :controller (fixture/controller))
                   (assoc-in host [:subject :workflow/id] (random-uuid))
                   (assoc-in host [:attempt :workflow/attempt-id] (random-uuid))
                   (update-in host [:attempt :authority/fence-generation] inc)
                   (assoc-in host [:reservation :capsule/id] (random-uuid))
                   (update-in host [:reservation :capsule/generation] inc)]]
      (is (false? (capsule/matches? other signed live))))))

(deftest ^{:stratum 0} test-replacement-or-ambiguous-ownership-refuses-both-issuance-and-reuse
  (let [{:keys [host receipt live]} (fixture/scenario :k8s)
        signed (capsule/issue host receipt live)
        owners [:pod "metadata" "ownerReferences"]]
    (doseq [bad (concat (for [kind (keys live)] (assoc-in live [kind "metadata" "uid"] "replacement"))
                        [(assoc-in live owners [])
                         (update-in live owners #(conj % (first %)))
                         (assoc-in live [:pod "metadata" "namespace"] "foreign")
                         (assoc-in live [:job "kind"] "Deployment")])]
      (is (nil? (capsule/issue host receipt bad)))
      (is (false? (capsule/matches? host signed bad))))
    (doseq [key [:capsule/id :capsule/generation :job-uid :pod-uid]]
      (is (nil? (capsule/issue host (update receipt :metadata dissoc key) live))))
    (is (nil? (capsule/issue host (update-in receipt [:metadata :capsule/generation] inc) live)))
    (is (nil? (capsule/issue host (assoc receipt :environment-id "unrelated") live))))
  (let [{:keys [host receipt live]} (fixture/scenario :vm)]
    (is (nil? (capsule/issue host receipt live)))))

(deftest ^{:stratum 0} test-only-the-original-signed-pod-may-report-container-exits
  (let [{:keys [host receipt live]} (fixture/scenario :k8s)
        signed (capsule/issue host receipt live)
        exit {"name" "task" "state" {"terminated" {"exitCode" 137 "containerID" "containerd://task"}}}
        ended (-> live
                  (assoc-in [:pod "metadata" "resourceVersion"] "29")
                  (assoc-in [:pod "spec"] {"restartPolicy" "Never" "containers" [{"name" "task"}]})
                  (assoc-in [:pod "status"] {"phase" "Failed" "containerStatuses" [exit]}))
        unknown {:termination/status :unconfirmed}]
    (is (= (assoc (select-keys signed [:capsule/id :capsule/generation :job-uid :pod-uid])
                  :termination/status :containers-exited :pod/resource-version "29")
           (capsule/observe-pod-exit host signed ended)))
    (doseq [observed [live (dissoc ended :pod)
                      (assoc-in ended [:pod "metadata" "uid"] "replacement")
                      (assoc-in ended [:job "metadata" "uid"] "replacement")
                      (assoc-in ended [:pod "status" "phase"] "Running")]]
      (is (= unknown (capsule/observe-pod-exit host signed observed))))
    (is (= unknown (capsule/observe-pod-exit host (dissoc signed :record/binding) ended)))
    (is (= unknown (capsule/observe-pod-exit (update-in host [:attempt :authority/fence-generation] inc)
                                             signed ended)))))

(comment (clojure.test/run-tests 'ai.miniforge.control-plane.capsule-identity-test))
