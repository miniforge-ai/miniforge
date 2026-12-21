;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.control-plane.capsule-job-exit-test
  (:require [ai.miniforge.control-plane.capsule-fixtures :as fixture]
            [ai.miniforge.control-plane.interface.capsule-identity :as identity]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} unknown {:termination/status :unconfirmed})

(defn- ^{:stratum 0} condition [kind] {"type" kind "status" "True"})

(defn- ^{:stratum 0} observe [{:keys [host signed live]}]
  (identity/observe-job-exit host signed live))

(defn- ^{:stratum 0} sibling [pod]
  (-> (fixture/exited-pod pod "containerd://second")
      (update "metadata" assoc "name" "second" "uid" "second-id" "resourceVersion" "22")
      (dissoc "kind" "apiVersion")))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} stopped []
  (let [{:keys [host receipt live]} (fixture/scenario :k8s)
        signed (identity/issue host receipt live)
        job (assoc (:job live) "status" {"conditions" [(condition "Failed")] "failed" 2})
        pod (fixture/exited-pod (:pod live) "containerd://first")
        listing {"apiVersion" "v1" "kind" "PodList" "metadata" {"resourceVersion" "28"}
                 "items" [pod (sibling pod)]}]
    {:host (assoc host :retained-pod-uids #{(:pod-uid signed) "second-id"})
     :signed signed
     :live (assoc (dissoc live :pod) :job job :job-before job :pod-list listing)}))

(defn- ^{:stratum 1} observed-status [scenario status]
  (let [job (assoc (get-in scenario [:live :job]) "status" status)]
    (observe (update scenario :live assoc :job-before job :job job))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-exit-evidence-is-scoped-to-the-signed-task-and-its-siblings
  (let [{:keys [signed] :as scenario} (stopped)
        items [:live :pod-list "items"]
        other (-> (first (get-in scenario items))
                  (assoc "metadata" {"uid" "foreign" "namespace" "tasks"
                                     "name" "unrelated" "resourceVersion" "23"})
                  (assoc-in ["status" "phase"] "Running"))
        expected (assoc (select-keys signed [:capsule/id :capsule/generation :job-uid :pod-uid])
                        :termination/status :job-and-pods-exited :job/resource-version "17"
                        :pod-list/resource-version "28" :pod/resource-versions {"worker-id" "17" "second-id" "22"})]
    (is (= expected (observe scenario)))
    (is (= expected (observe (update-in scenario items conj other))))
    (let [suspect (assoc-in other ["metadata" "labels" "batch.kubernetes.io/controller-uid"] (:job-uid signed))]
      (is (= unknown (observe (update-in scenario items conj suspect)))))
    (is (= expected (observe (update-in scenario items #(vec (reverse %))))))))

(deftest ^{:stratum 2} test-no-exit-proof-from-absence-or-unstable-identity
  (let [scenario (stopped)]
    (doseq [[path value] [[[:host :retained-pod-uids] nil]
                          [[:host :retained-pod-uids] #{"worker-id"}]
                          [[:host :retained-pod-uids] #{"second-id"}]
                          [[:host :attempt :workflow/attempt-id] (random-uuid)]
                          [[:signed :record/binding] nil]
                          [[:live :job-before] nil]
                          [[:live :job] nil]
                          [[:live :job-before "metadata" "resourceVersion"] "16"]
                          [[:live :namespace "metadata" "uid"] "reused"]
                          [[:live :pod-list "kind"] "List"]
                          [[:live :pod-list "metadata" "resourceVersion"] ""]
                          [[:live :pod-list "metadata" "continue"] "another-page"]
                          [[:live :pod-list "metadata" "remainingItemCount"] 1]
                          [[:live :pod-list "items"] []]]]
      (is (= unknown (observe (assoc-in scenario path value))) (str path)))))

(deftest ^{:stratum 2} test-a-terminal-job-never-masks-a-surviving-or-replaced-sibling
  (let [scenario (stopped)
        items [:live :pod-list "items"]
        original (first (get-in scenario items))]
    (is (= unknown (observe (update-in scenario items pop))))
    (is (= unknown (observe (update-in scenario items conj original))))
    (doseq [[path value] [[["metadata" "uid"] "reused"]
                          [["metadata" "name"] "worker"]
                          [["metadata" "resourceVersion"] nil]
                          [["metadata" "ownerReferences" 0 "uid"] "foreign"]
                          [["metadata" "namespace"] "foreign"]
                          [["status" "phase"] "Running"]
                          [["status" "containerStatuses"] []]
                          [["status" "containerStatuses" 0 "state" "terminated" "containerID"] "containerd://first"]
                          [["status" "containerStatuses" 0 "state"] {"running" {}}]]]
      (is (= unknown (observe (assoc-in scenario (into (conj items 1) path) value))) (str path)))))

(deftest ^{:stratum 2} test-require-a-terminal-condition-and-settled-controller-accounting
  (let [scenario (stopped)
        status (get-in scenario [:live :job "status"])
        failed (condition "Failed")
        complete (condition "Complete")]
    (doseq [delta [{"active" 1} {"ready" 1} {"terminating" 1} {"failed" 1}
                   {"uncountedTerminatedPods" {"failed" ["second-id"]}}
                   {"conditions" []} {"conditions" [complete]}
                   {"conditions" [failed complete]} {"conditions" [failed failed]}
                   {"conditions" [(condition "FailureTarget")]}
                   {"conditions" [(assoc failed "status" "False")]}]]
      (is (= unknown (observed-status scenario (merge status delta))) (str delta)))))

(deftest ^{:stratum 2} test-a-successful-single-pod-job-also-needs-current-exit-evidence
  (let [items [:live :pod-list "items"]
        scenario (-> (stopped)
                     (assoc-in [:host :retained-pod-uids] #{"worker-id"})
                     (update-in items pop)
                     (assoc-in (into items [0 "status" "phase"]) "Succeeded")
                     (assoc-in (into items [0 "status" "containerStatuses" 0 "state" "terminated" "exitCode"]) 0))
        result (observed-status scenario {"conditions" [(condition "Complete")] "succeeded" 1})]
    (is (= :job-and-pods-exited (:termination/status result)))
    (is (= {"worker-id" "17"} (:pod/resource-versions result)))))

(comment (clojure.test/run-tests 'ai.miniforge.control-plane.capsule-job-exit-test))
