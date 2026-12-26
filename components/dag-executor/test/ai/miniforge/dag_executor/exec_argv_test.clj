;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under Apache 2.0.
(ns ai.miniforge.dag-executor.exec-argv-test
  "`exec-argv` gives the host argv that runs a command in an environment
   the way `execute!` runs it, for a caller that runs the process itself;
   the Kubernetes workspace commands run in the caller's workdir. No process
   is started here."
  (:require
   [ai.miniforge.dag-executor.interface :as dag-exec]
   [ai.miniforge.dag-executor.protocols.executor :as proto]
   [ai.miniforge.dag-executor.protocols.impl.host-guarded :as host-guarded]
   [ai.miniforge.dag-executor.protocols.impl.kubernetes :as kubernetes]
   [ai.miniforge.dag-executor.protocols.impl.kubernetes-client :as client]
   [ai.miniforge.dag-executor.protocols.impl.kubernetes-exec :as kubernetes-exec]
   [ai.miniforge.dag-executor.protocols.impl.runtime.deadline :as deadline]
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.environment-deadline :as env-deadline]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli :as oci-cli]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.container :as oci-ctr]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :as oci-run]
   [ai.miniforge.dag-executor.protocols.impl.unavailable :as unavailable]
   [ai.miniforge.dag-executor.protocols.impl.worktree.executor :as worktree]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.java.shell :as shell]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} deadline-ms 60000)

(defn- ^{:stratum 0} podman-executor []
  (oci-cli/create-oci-cli-executor {:runtime-kind :podman :image "test:latest"}))

(deftest ^{:stratum 0} test-kubernetes-persist-and-restore-run-git-in-the-callers-workdir
  (let [executor (kubernetes/create-kubernetes-executor {:namespace "capsules"})
        workdirs (atom [])]
    (with-redefs [client/get-pod-for-job (fn [& _] (result/ok {:pod-name "pod-1"}))
                  kubernetes-exec/exec-in-pod (fn [_kubectl _ns _pod _command opts _started]
                                                (swap! workdirs conj (get opts :workdir ::absent))
                                                (result/ok {:exit-code 1 :stdout "" :stderr "stop here"}))]
      (doseq [[label persist!] [["persist" proto/persist-workspace!] ["restore" proto/restore-workspace!]]]
        (testing (str "given " label " with a workdir → git runs in it")
          (reset! workdirs [])
          (persist! executor "job-1" {:branch "task/a" :workdir "/workspace/checkout"})
          (is (= ["/workspace/checkout"] (distinct @workdirs))))
        (testing (str "given " label " without one → in the Pod's working directory, not a default path")
          (reset! workdirs [])
          (persist! executor "job-1" {:branch "task/a"})
          (is (= [nil] (distinct @workdirs))))))))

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
  (testing "given a host-guarded executor → its delegate's answer, unsupported around a worktree"
    (is (= (proto/exec-argv (podman-executor) "env-1" ["claude"] {:workdir "/w"})
           (proto/exec-argv (host-guarded/->HostGuardedExecutor (podman-executor))
                            "env-1" ["claude"] {:workdir "/w"})))
    (is (= :unsupported
           (get-in (proto/exec-argv (host-guarded/guard-host-git
                                     (worktree/create-worktree-executor {:base-path "/nonexistent-base"}))
                                    "env-1" ["claude"] {})
                   [:error :code]))))
  (testing "given an unavailable executor → its selection failure"
    (is (= (unavailable/selection-failure {:code :no-runtime :message "none"})
           (proto/exec-argv (unavailable/->UnavailableExecutor {:code :no-runtime :message "none"})
                            "env-1" ["claude"] {})))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-deadline-puts-the-command-under-the-supervisor
  (testing "given a 60-second deadline → sh runs the supervisor script, then the command"
    (is (= ["sh" "-c"] (take 2 supervised)))
    (is (= ["claude" "-p"] (take-last 2 supervised)))
    (is (< 2 (count (drop-last 2 supervised))))))

(deftest ^{:stratum 2} test-kubernetes-exec-argv
  (let [lookups (atom 0)
        until-seen (atom ::none)
        budget-from (atom ::none)
        ;; The time the lookup takes: the clock the budget is read from
        ;; advances only by it.
        elapsed-ns (atom 0)
        executor (kubernetes/create-kubernetes-executor {:namespace "capsules"})
        argv-of (fn [job opts] (:argv (:data (proto/exec-argv executor job ["claude" "-p"] opts))))]
    (with-redefs [deadline/remaining-ns (fn [until]
                                          (reset! budget-from until)
                                          (- (* deadline-ms deadline/nanos-per-ms) @elapsed-ns))
                  client/get-pod-for-job (fn [_kubectl _ns job until]
                                           (swap! lookups inc)
                                           (reset! until-seen until)
                                           (case job
                                             "job-1" (result/ok {:pod-name "pod-1"})
                                             "job-8" (result/ok {:pod-name "pod-8"})
                                             "job-7" (do (swap! elapsed-ns + (* 15000 deadline/nanos-per-ms))
                                                         (result/ok {:pod-name "pod-7"}))
                                             (result/err :pod-not-found "no pod")))]
      (testing "given a job → kubectl exec on its pod, the supervised command; the pod is looked up once"
        (dotimes [_ 2]
          (is (= (into [(client/executable nil) "exec" "pod-1" "-n" "capsules" "-c" "task" "-i" "--"] supervised)
                 (argv-of "job-1" {:timeout-ms deadline-ms}))))
        (is (= 1 @lookups)))
      (testing "given a lookup that takes 15 s of a 60 s deadline → it ends at the call's deadline; the supervisor gets 45 s of it"
        (let [t0 (System/nanoTime)
              argv (argv-of "job-7" {:timeout-ms deadline-ms})
              t1 (System/nanoTime)
              span (* deadline-ms deadline/nanos-per-ms)]
          (is (<= (+ t0 span) @until-seen (+ t1 span)))
          (is (= @until-seen @budget-from))
          (is (= (into [(client/executable nil) "exec" "pod-7" "-n" "capsules" "-c" "task" "-i" "--"]
                       (env-deadline/supervised-argv 45000 ["claude" "-p"]))
                 argv))))
      (testing "given no deadline → the lookup gets none, and the command no supervisor, as execute!"
        (reset! elapsed-ns 0)
        (is (= [(client/executable nil) "exec" "pod-8" "-n" "capsules" "-c" "task" "--" "claude" "-p"]
               (argv-of "job-8" {})))
        (is (nil? @until-seen)))
      (testing "given a workdir → the command runs in it, as execute!"
        (is (= [(client/executable nil) "exec" "pod-8" "-n" "capsules" "-c" "task" "--"
                "sh" "-c" kubernetes-exec/run-in-workdir "sh" "/workspace/checkout" "claude" "-p"]
               (argv-of "job-8" {:workdir "/workspace/checkout"}))))
      (testing "given a job with no pod → the lookup's error"
        (is (= :pod-not-found (get-in (proto/exec-argv executor "job-2" ["claude"] {}) [:error :code]))))
      (testing "given an empty env map → not refused"
        (is (result/ok? (proto/exec-argv executor "job-1" ["claude"] {:env {}}))))
      (testing "given env entries, keyword and string keys mixed → refused before any lookup, naming them"
        (reset! lookups 0)
        (doseq [[env names] [[{"B" "2" "A" "1"} "[\"A\" \"B\"]"] [{:A "1" "B" "2"} "[:A \"B\"]"]]]
          (let [r (proto/exec-argv executor "job-3" ["claude"] {:env env})]
            (is (= :env-unsupported (get-in r [:error :code])))
            (is (= (messages/t :executor/exec-argv-env {:names names}) (get-in r [:error :message])))))
        (is (zero? @lookups))))
    (testing "given a lookup that throws → an exec-failed result with its message"
      (with-redefs [client/get-pod-for-job (fn [& _] (throw (ex-info "api down" {})))]
        (is (= {:code :exec-failed :message "api down"}
               (select-keys (:error (proto/exec-argv executor "job-5" ["claude"] {})) [:code :message])))))
    (testing "given a lookup that throws an Error → the Error, not a result"
      (with-redefs [client/get-pod-for-job (fn [& _] (throw (AssertionError. "broken")))]
        (is (thrown? AssertionError (proto/exec-argv executor "job-9" ["claude"] {})))))
    ;; The transports answer an interrupt with a failed reply and the flag
    ;; set; one that throws it, as a JDK wait does, clears the flag.
    (doseq [[label opts interrupt!]
            [["a lookup that throws it, the flag cleared" {}
              #(with-redefs [client/get-pod-for-job (fn [& _] (throw (InterruptedException. "stop")))] (%))]
             ["kubectl through shell/sh, with no deadline" {}
              #(with-redefs [shell/sh (fn [& _] (throw (InterruptedException.)))] (%))]
             ;; The deadline transport reads the flag before it starts
             ;; kubectl, so no process is started.
             ["the deadline transport" {:timeout-ms deadline-ms}
              #(do (.interrupt (Thread/currentThread)) (%))]]]
      (testing (str "given an interrupt: " label " → InterruptedException, the thread's flag set")
        (let [thrown (try (interrupt! #(proto/exec-argv executor "job-6" ["claude"] opts))
                          nil
                          (catch InterruptedException e e))
              ;; Read (and clear) the flag before `is`, which clears it.
              flag (Thread/interrupted)]
          (is (some? thrown))
          (is flag))))))

(deftest ^{:stratum 2} test-oci-exec-argv
  (testing "given a deadline and a workdir → podman exec -i -w, the container, the supervised command"
    (is (= (into [(podman) "exec" "-i" "-w" "/workspace" "c1"] supervised)
           (:argv (:data (dag-exec/exec-argv (podman-executor) "c1" ["claude" "-p"]
                                             {:timeout-ms deadline-ms :workdir "/workspace"}))))))
  (testing "given no deadline → execute!'s default deadline, so the command is still supervised"
    (is (= (into [(podman) "exec" "-i" "c1"] (env-deadline/supervised-argv oci-run/default-exec-timeout-ms ["claude" "-p"]))
           (:argv (:data (dag-exec/exec-argv (podman-executor) "c1" ["claude" "-p"] {}))))))
  (testing "given an empty env map → not refused"
    (is (result/ok? (dag-exec/exec-argv (podman-executor) "c1" ["claude"] {:env {}}))))
  (testing "given env entries, keyword and string keys mixed → refused, naming them"
    (doseq [[env names] [[{"B" "2" "A" "1"} "[\"A\" \"B\"]"] [{:A "1" "B" "2"} "[:A \"B\"]"]]]
      (let [r (dag-exec/exec-argv (podman-executor) "c1" ["claude"] {:env env})]
        (is (result/err? r))
        (is (= :env-unsupported (get-in r [:error :code])))
        (is (= (messages/t :executor/exec-argv-env {:names names}) (get-in r [:error :message]))))))
  (doseq [opts [{:timeout-ms deadline-ms :workdir "/workspace"} {} {:timeout-ms nil}]]
    (testing (str "given the same call to execute! → the runtime runs the same arguments: " (pr-str opts))
      (let [seen (atom nil)
            started 1000]
        ;; The budget is read from the deadline and the fixed start, so time
        ;; spent before it is read cannot shorten it.
        (with-redefs [env-deadline/budget-ms (fn [close-at] (quot (- close-at started) 1000000))
                      oci-run/run-runtime-process-until (fn [_close-at _host-ms _descriptor args]
                                                          (reset! seen (vec args))
                                                          {:exit 0 :out "" :err ""})]
          (oci-ctr/exec-in-container (:descriptor (podman-executor)) "c1" ["claude" "-p"] opts started))
        (is (= (vec (rest (:argv (:data (dag-exec/exec-argv (podman-executor) "c1" ["claude" "-p"] opts)))))
               @seen))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.dag-executor.exec-argv-test)
  :leave-this-here)
