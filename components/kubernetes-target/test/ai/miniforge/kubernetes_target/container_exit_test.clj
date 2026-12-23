;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.kubernetes-target.container-exit-test
  (:require [ai.miniforge.kubernetes-target.interface :as target]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} exit [name]
  (let [id (str "containerd://" name)]
    {"name" name "containerID" id
     "state" {"terminated" {"exitCode" 0 "containerID" id}}}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} observed-pod []
  {"spec" {"restartPolicy" "Never" "containers" [{"name" "task"} {"name" "proxy"}]
           "initContainers" [{"name" "bootstrap"}] "ephemeralContainers" [{"name" "debug"}]}
   "status" {"phase" "Succeeded" "containerStatuses" (mapv exit ["proxy" "task"])
             "initContainerStatuses" [(exit "bootstrap")] "ephemeralContainerStatuses" [(exit "debug")]}})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-only-the-required-workload-and-complete-current-exits-qualify
  (let [pod (observed-pod)
        confirmed? #(target/containers-exited? % "task")]
    (is (confirmed? pod))
    (is (confirmed? (assoc-in pod ["status" "phase"] "Failed")))
    (is (not (target/containers-exited? pod "debug")))
    (doseq [group ["containerStatuses" "initContainerStatuses" "ephemeralContainerStatuses"]]
      (let [path ["status" group 0]
            status (get-in pod path)]
        (doseq [bad [(dissoc status "state")
                     (assoc status "containerID" "containerd://another")
                     (assoc status "lastState" (get status "state") "state" {"running" {}})
                     (assoc-in status ["state" "terminated" "exitCode"] nil)]]
          (is (false? (confirmed? (assoc-in pod path bad)))))))
    (doseq [unknown [nil {} (dissoc pod "status")
                     (assoc-in pod ["status" "phase"] "Running")
                     (assoc-in pod ["spec" "restartPolicy"] "Always")
                     (update-in pod ["spec" "containers"] conj {"name" "late"})
                     (assoc-in pod ["status" "containerStatuses"] [(exit "task") (exit "task")])]]
      (is (false? (confirmed? unknown))))))

(deftest ^{:stratum 2} test-pods-cannot-share-exit-evidence
  (let [pod (observed-pod)
        other (-> pod
                  (assoc "spec" {"restartPolicy" "Never" "containers" [{"name" "task"}]})
                  (assoc-in ["status" "containerStatuses"] [(assoc (exit "other") "name" "task")])
                  (update "status" dissoc "initContainerStatuses" "ephemeralContainerStatuses"))
        exited? #(target/pod-group-exited? % "task")]
    (is (exited? [pod other]))
    (is (not (exited? [])))
    (is (not (exited? [pod pod])))
    (is (not (exited? [pod (assoc-in other ["status" "phase"] "Running")])))))

(comment (clojure.test/run-tests 'ai.miniforge.kubernetes-target.container-exit-test))
