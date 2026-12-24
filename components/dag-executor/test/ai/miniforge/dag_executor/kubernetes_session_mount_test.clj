;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under Apache 2.0.
(ns ai.miniforge.dag-executor.kubernetes-session-mount-test
  "A Kubernetes capsule mounts its session files read-only, runs as uid 1000
   on a read-only root, and has writable /workspace, /tmp and HOME. The Pod
   spec and the session writer's kubectl calls are checked as data; no
   cluster is used."
  (:require
   [ai.miniforge.dag-executor.capsule-paths :as capsule-paths]
   [ai.miniforge.dag-executor.protocols.executor :as proto]
   [ai.miniforge.dag-executor.protocols.impl.kubernetes :as kubernetes]
   [ai.miniforge.dag-executor.protocols.impl.kubernetes-client :as client]
   [ai.miniforge.dag-executor.protocols.impl.kubernetes-job-resources :as resources]
   [ai.miniforge.dag-executor.protocols.impl.kubernetes-task-token :as task-token]
   [ai.miniforge.dag-executor.protocols.impl.runtime.deadline :as deadline]
   [ai.miniforge.dag-executor.protocols.impl.runtime.deadline-capture :as capture]
   [ai.miniforge.dag-executor.protocols.impl.runtime.deadline-command :as command]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.test :refer [deftest is testing]]
   [clojure.walk :as walk]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} pod-spec []
  (get-in (kubernetes/build-job-spec "job-1" "capsules" "docker.io/library/alpine@sha256:1" "/workspace"
                                     {:HOME "/root" "A" "1"} {:resources/timeout-seconds 60} "task-1")
          [:spec :template]))

(defn- ^{:stratum 0} container [spec container-name]
  (some #(when (= container-name (:name %)) %) (get-in spec [:spec :containers])))

(defn- ^{:stratum 0} mounts [c]
  (into {} (map (juxt :mountPath identity)) (:volumeMounts c)))

(deftest ^{:stratum 0} test-session-files-go-through-the-writer-container
  (let [calls (atom [])
        executor (kubernetes/create-kubernetes-executor {:namespace "capsules"})]
    (swap! (:pod-cache executor) assoc "job-1" "pod-1")
    (with-redefs [client/run-kubectl-bounded (fn [_kubectl timeout-ms payload & args]
                                               (swap! calls conj (cond-> (conj (vec args) timeout-ms)
                                                                   payload (conj :in (String. ^bytes payload "UTF-8"))))
                                               {:exit 0 :out "" :err ""})]
      (testing "given two files → one exec into the writer per file, the content on stdin"
        (is (= {:dir (capsule-paths/session-dir "s-1")}
               (:data (proto/write-session-files! executor "job-1" "s-1" {"a.json" "{}" "b.json" "[]"}))))
        (is (= #{["exec" "-i" "pod-1" "-n" "capsules" "-c" "session-writer" "--" "sh" "-c"
                  "umask 022 && mkdir -p \"$1\" && cat > \"$1/$2\"" "sh" "/run/miniforge-session/s-1" "a.json" client/copy-timeout-ms :in "{}"]
                 ["exec" "-i" "pod-1" "-n" "capsules" "-c" "session-writer" "--" "sh" "-c"
                  "umask 022 && mkdir -p \"$1\" && cat > \"$1/$2\"" "sh" "/run/miniforge-session/s-1" "b.json" client/copy-timeout-ms :in "[]"]}
               (set @calls))))
      (testing "given removal → rm -rf of the session's directory in the writer"
        (reset! calls [])
        (is (true? (get-in (proto/remove-session-files! executor "job-1" "s-1") [:data :removed?])))
        (is (= [["exec" "pod-1" "-n" "capsules" "-c" "session-writer" "--" "rm" "-rf" "/run/miniforge-session/s-1"
                 client/copy-timeout-ms]]
               @calls)))
      (testing "given a name that is not plain, or no pod → refused, nothing run"
        (reset! calls [])
        (is (= :invalid-session-files
               (get-in (proto/write-session-files! executor "job-1" "../s" {"a.json" ""}) [:error :code])))
        (is (= :invalid-session-files
               (get-in (proto/write-session-files! executor "job-1" "s-1" {"../a.json" ""}) [:error :code])))
        (is (= :invalid-session-files
               (get-in (proto/remove-session-files! executor "job-1" "..") [:error :code])))
        (is (= :pod-not-found (get-in (proto/write-session-files! executor "job-2" "s-1" {"a" ""}) [:error :code])))
        (is (= :pod-not-found (get-in (proto/remove-session-files! executor "job-2" "s-1") [:error :code])))
        (is (empty? @calls))))
    (with-redefs [client/run-kubectl-bounded (fn [& _] {:exit 1 :out "" :err "denied"})]
      (testing "given a failed exec → its error, for writing and for removal"
        (is (= ["denied" :session-files-failed]
               ((juxt (comp :message :error) (comp :code :error))
                (proto/write-session-files! executor "job-1" "s-1" {"a.json" "{}"}))))
        (is (= :session-files-failed
               (get-in (proto/remove-session-files! executor "job-1" "s-1") [:error :code])))))
    (with-redefs [client/run-kubectl-bounded (fn [& args] (if (some #{"b.json"} args) {:exit 1 :err "full"} {:exit 0}))]
      (testing "given a later file's exec failing → the write fails with its error"
        (is (= "full" (get-in (proto/write-session-files! executor "job-1" "s-1" {"a.json" "{}" "b.json" "[]"})
                              [:error :message])))))))

(deftest ^{:stratum 0} test-kubectl-cp-reaches-the-task-container-within-a-bound
  (let [calls (atom [])]
    (with-redefs [client/run-kubectl-bounded (fn [& args] (swap! calls conj (vec args)) {:exit 1 :out "" :err "stopped"})]
      (testing "given a copy in either direction → kubectl cp -c task, bounded, its failure returned"
        (is (= [:copy-failed "stopped"]
               ((juxt :code :message) (:error (kubernetes/copy-to-pod "k" "ns" "pod-1" "/l" "/r")))))
        (is (= :copy-failed (get-in (kubernetes/copy-from-pod "k" "ns" "pod-1" "/r" "/l") [:error :code])))
        (is (= [["k" client/copy-timeout-ms nil "cp" "-c" "task" "/l" "ns/pod-1:/r"]
                ["k" client/copy-timeout-ms nil "cp" "-c" "task" "ns/pod-1:/r" "/l"]]
               @calls))))
    (with-redefs [client/run-kubectl-bounded (constantly {:exit 0 :out "" :err ""})]
      (testing "given a copy that succeeds → ok, in either direction"
        (is (every? result/ok? [(kubernetes/copy-to-pod "k" "ns" "pod-1" "/l" "/r")
                               (kubernetes/copy-from-pod "k" "ns" "pod-1" "/r" "/l")]))))))

(deftest ^{:stratum 0} test-a-bounded-kubectl-call-names-why-it-stopped
  (let [seen (atom nil)]
    (testing "given a run stopped at its deadline → a failed reply naming the call, the bound and the reason"
      (with-redefs [command/run! (fn [until argv payload] (reset! seen [until argv payload]) (capture/failure :deadline))]
        (let [before (deadline/after-ms 250)
              reply (client/run-kubectl-bounded "k" 250 (byte-array 1) "cp" "a" "b")
              after (deadline/after-ms 250)
              [until argv payload] @seen]
          (is (= (messages/t :kubernetes/kubectl-stopped {:op "cp" :ms 250 :reason "deadline"}) (:err reply)))
          (is (= [:deadline ["k" "cp" "a" "b"] 1] [(:reason reply) argv (count payload)]))
          (is (pos? (:exit reply)) "a stopped run is a failure")
          (is (<= before until after) "the deadline starts with the call"))))
    (testing "given a run that finished → its reply unchanged"
      (with-redefs [command/run! (constantly {:exit 3 :out "o" :err "e"})]
        (is (= {:exit 3 :out "o" :err "e"} (client/run-kubectl-bounded "k" 250 nil "cp")))))))

(deftest ^{:stratum 0} test-a-workdir-the-volume-cannot-mount-at-is-refused
  (testing "given a capsule mount, a directory above one, a path under the session mount, or a relative path → refused before any kubectl call"
    (with-redefs [command/run! (fn [& _] (throw (AssertionError. "kubectl ran")))]
      (doseq [workdir ["/tmp" "/tmp/" "//tmp" "/a/../tmp" capsule-paths/home "/home" "/run" "/" "/x/.." capsule-paths/session-mount
                       (str capsule-paths/session-mount "/repo") "repo" "relative" "" "/.." "/a/../.." "/home/agent/../agent"]]
        (let [refused (proto/acquire-environment! (kubernetes/create-kubernetes-executor {:namespace "capsules"})
                                                  (random-uuid) {:workdir workdir})]
          (is (= :workdir-refused (get-in refused [:error :code])) workdir)
          (is (= (messages/t :kubernetes/workdir-refused
                             {:workdir workdir :mounts (str "/tmp, " capsule-paths/home ", " capsule-paths/session-mount)})
                 (get-in refused [:error :message])))))))
  (testing "given the default, a path of its own, or one under /tmp or HOME → not refused; compared as POSIX segments on any host"
    (doseq [workdir [nil "/workspace" "/repo" "/repo/" "/tmp/repo" "/tmp/./x" (str capsule-paths/home "/repo") "/tmpx"
                     "/run/miniforge-sessionx"]]
      (is (nil? (resources/workdir-refusal workdir)) (pr-str workdir))))
  (testing "given a path to normalize → its POSIX form, the separator `/` whatever the host's"
    (is (= ["tmp" "x"] (resources/workdir-segments "/tmp/./x")))
    (is (= "/repo" (resources/capsule-workdir "//x/../repo/.")))
    (is (= "/a/b" (resources/capsule-workdir "/a//b/./")))
    (is (= "/workspace" (resources/capsule-workdir nil)))
    (is (nil? (resources/capsule-workdir "/..")))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-pod-runs-as-uid-1000-on-a-read-only-root
  (let [spec (pod-spec)
        task (container spec "task")
        writer (container spec "session-writer")
        [init & more] (get-in spec [:spec :initContainers])]
    (is (and (= "git-config" (:name init)) (nil? more)) "one init container")
    (testing "given the pod → uid and gid 1000, not root, the runtime's seccomp profile"
      (is (= {:runAsUser 1000 :runAsGroup 1000 :fsGroup 1000 :runAsNonRoot true :seccompProfile {:type "RuntimeDefault"}}
             (get-in spec [:spec :securityContext]))))
    (testing "given each container → a read-only root, no escalation, no capabilities; the writer as uid 1001"
      (doseq [c [task init (assoc writer :securityContext (dissoc (:securityContext writer) :runAsUser :runAsGroup))]]
        (is (= {:runAsNonRoot true :readOnlyRootFilesystem true :allowPrivilegeEscalation false
                :capabilities {:drop ["ALL"]}}
               (:securityContext c))))
      (is (= [1001 1001] ((juxt :runAsUser :runAsGroup) (:securityContext writer)))))
    (testing "given the git-config init container → the image's global git config written to HOME, only HOME mounted"
      (is (= ["sh" "-c" resources/git-config-script] (:command init)))
      (is (= [{:name "HOME" :value capsule-paths/home}] (:env init)))
      (is (= {capsule-paths/home nil} (update-vals (mounts init) :readOnly))))
    (testing "given the task container → writable /workspace, /tmp and HOME, the session mount read-only"
      (is (= {"/workspace" nil "/tmp" nil capsule-paths/home nil capsule-paths/session-mount true}
             (update-vals (mounts task) :readOnly)))
      (is (= [{:name "HOME" :value capsule-paths/home}]
             (filter #(= "HOME" (:name %)) (:env task))) "the caller's HOME is replaced")
      (is (some #{{:name "A" :value "1"}} (:env task))))
    (testing "given the root-owned workdir volume → the workdir alone is safe for git, after the caller's entries (a count given as a number too)"
      (is (= #{{:name "GIT_CONFIG_COUNT" :value "1"} {:name "GIT_CONFIG_KEY_0" :value "safe.directory"}
               {:name "GIT_CONFIG_VALUE_0" :value "/workspace"}}
             (set (filter #(re-find #"^GIT_CONFIG" (:name %)) (:env task)))))
      (let [env (:env (container (get-in (kubernetes/build-job-spec "job-1" "capsules" "i" "/workspace"
                                                                    {:GIT_CONFIG_COUNT 1 "GIT_CONFIG_KEY_0" "a.b"} {} "t")
                                         [:spec :template]) "task"))]
        (is (= #{{:name "GIT_CONFIG_COUNT" :value "2"} {:name "GIT_CONFIG_KEY_1" :value "safe.directory"}}
               (set (filter (comp #{"GIT_CONFIG_COUNT" "GIT_CONFIG_KEY_1"} :name) env))))))
    (testing "given a workdir other than /workspace, also unnormalized → the workspace volume is mounted at its normal form, the working and safe directory"
      (doseq [workdir ["/repo" "/repo/" "//x/../repo/."]]
        (let [task (container (get-in (kubernetes/build-job-spec "job-1" "capsules" "i" workdir {} {} "t") [:spec :template])
                              "task")]
          (is (= "/repo" (:workingDir task)) workdir)
          (is (= "workspace" (:name (get (mounts task) "/repo"))))
          (is (not (contains? (mounts task) "/workspace")))
          (is (some #{{:name "GIT_CONFIG_VALUE_0" :value "/repo"}} (:env task))))))
    (testing "given no workdir → the workspace volume at /workspace"
      (let [task (container (get-in (kubernetes/build-job-spec "job-1" "capsules" "i" nil {} {} "t") [:spec :template])
                            "task")]
        (is (= "workspace" (:name (get (mounts task) "/workspace"))))))
    (testing "given the writer → only the session volume, writable"
      (is (= {capsule-paths/session-mount nil} (update-vals (mounts writer) :readOnly))))
    (testing "given the volumes → all emptyDir, and no service account token reaches the pod"
      (is (= #{"workspace" "tmp" "home" "session"} (set (map :name (get-in spec [:spec :volumes])))))
      (is (every? :emptyDir (get-in spec [:spec :volumes])))
      (is (task-token/mount-disabled? (walk/stringify-keys (:spec spec)))))
    (testing "given kubectl exec and cp → they reach the task container"
      (is (= "task" (get-in spec [:metadata :annotations "kubectl.kubernetes.io/default-container"]))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.dag-executor.kubernetes-session-mount-test)
  :leave-this-here)
