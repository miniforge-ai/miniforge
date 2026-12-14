;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under Apache 2.0.
(ns ai.miniforge.dag-executor.exec-argv-test
  "`exec-argv` gives the host argv that runs a command in an environment
   the way `execute!` runs it, for a caller that runs the process itself.
   No process is started here."
  (:require
   [ai.miniforge.dag-executor.interface :as dag-exec]
   [ai.miniforge.dag-executor.protocols.executor :as proto]
   [ai.miniforge.dag-executor.protocols.impl.host-guarded :as host-guarded]
   [ai.miniforge.dag-executor.protocols.impl.kubernetes :as kubernetes]
   [ai.miniforge.dag-executor.protocols.impl.kubernetes-client :as client]
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.environment-deadline :as env-deadline]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli :as oci-cli]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.container :as oci-ctr]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :as oci-run]
   [ai.miniforge.dag-executor.protocols.impl.worktree.executor :as worktree]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} deadline-ms 60000)

(defn- ^{:stratum 0} podman-executor []
  (oci-cli/create-oci-cli-executor {:runtime-kind :podman :image "test:latest"}))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} supervised
  "The supervised `claude -p` that a 60-second deadline gives."
  (env-deadline/supervised-argv deadline-ms ["claude" "-p"]))

(defn- ^{:stratum 1} podman
  "The podman executable the executor's descriptor names."
  []
  (descriptor/executable (:descriptor (podman-executor))))

(deftest ^{:stratum 1} test-host-executors-give-no-exec-argv
  (testing "given a worktree executor → unsupported: its commands run on this host"
    (is (= :unsupported
           (get-in (proto/exec-argv (worktree/create-worktree-executor {:base-path "/nonexistent-base"})
                                    "env-1" ["claude"] {})
                   [:error :code]))))
  (testing "given a host-guarded executor → its delegate's answer"
    (is (= (proto/exec-argv (podman-executor) "env-1" ["claude"] {:workdir "/w"})
           (proto/exec-argv (host-guarded/->HostGuardedExecutor (podman-executor))
                            "env-1" ["claude"] {:workdir "/w"})))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-deadline-puts-the-command-under-the-supervisor
  (testing "given a 60-second deadline → sh runs the supervisor script, then the command"
    (is (= ["sh" "-c"] (take 2 supervised)))
    (is (= ["claude" "-p"] (take-last 2 supervised)))
    (is (< 2 (count (drop-last 2 supervised))))))

(deftest ^{:stratum 2} test-kubernetes-exec-argv
  (let [lookups (atom 0)
        executor (kubernetes/create-kubernetes-executor {:namespace "capsules"})]
    (with-redefs [client/get-pod-for-job (fn [_kubectl _ns job _until]
                                           (swap! lookups inc)
                                           (if (= "job-1" job)
                                             (result/ok {:pod-name "pod-1"})
                                             (result/err :pod-not-found "no pod")))]
      (testing "given a job → kubectl exec on its pod, the supervised command; the pod is looked up once"
        (dotimes [_ 2]
          (is (= (into [(client/executable nil) "exec" "pod-1" "-n" "capsules" "-i" "--"] supervised)
                 (:argv (:data (proto/exec-argv executor "job-1" ["claude" "-p"] {:timeout-ms deadline-ms}))))))
        (is (= 1 @lookups)))
      (testing "given a job with no pod → the lookup's error"
        (is (= :pod-not-found (get-in (proto/exec-argv executor "job-2" ["claude"] {}) [:error :code]))))
      (testing "given env entries → refused before any lookup, naming them"
        (reset! lookups 0)
        (let [r (proto/exec-argv executor "job-3" ["claude"] {:env {"B" "2" "A" "1"}})]
          (is (= :env-unsupported (get-in r [:error :code])))
          (is (= (messages/t :executor/exec-argv-env {:names "[\"A\" \"B\"]"}) (get-in r [:error :message]))))
        (is (zero? @lookups))))))

(deftest ^{:stratum 2} test-oci-exec-argv
  (testing "given a deadline and a workdir → podman exec -i -w, the container, the supervised command"
    (is (= (into [(podman) "exec" "-i" "-w" "/workspace" "c1"] supervised)
           (:argv (:data (dag-exec/exec-argv (podman-executor) "c1" ["claude" "-p"]
                                             {:timeout-ms deadline-ms :workdir "/workspace"}))))))
  (testing "given no deadline → no -i and no supervisor"
    (is (= [(podman) "exec" "c1" "claude" "-p"]
           (:argv (:data (dag-exec/exec-argv (podman-executor) "c1" ["claude" "-p"] {}))))))
  (testing "given env entries → refused, naming them"
    (let [r (dag-exec/exec-argv (podman-executor) "c1" ["claude"] {:env {"B" "2" "A" "1"}})]
      (is (result/err? r))
      (is (= :env-unsupported (get-in r [:error :code])))
      (is (= (messages/t :executor/exec-argv-env {:names "[\"A\" \"B\"]"}) (get-in r [:error :message])))))
  (testing "given the same call to execute! → the runtime runs the same arguments"
    (let [seen (atom nil)]
      ;; The budget is fixed: time spent before it is read would shorten it.
      (with-redefs [env-deadline/budget-ms (constantly deadline-ms)
                    oci-run/run-runtime-process-until (fn [_close-at _host-ms _descriptor args]
                                                        (reset! seen (vec args))
                                                        {:exit 0 :out "" :err ""})]
        (oci-ctr/exec-in-container (:descriptor (podman-executor)) "c1" ["claude" "-p"]
                                   {:timeout-ms deadline-ms :workdir "/workspace"} (System/nanoTime)))
      (is (= (into ["exec" "-i" "-w" "/workspace" "c1"] supervised)
             (vec (take (+ 5 (count supervised)) @seen)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.dag-executor.exec-argv-test)
  :leave-this-here)
