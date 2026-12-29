;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under Apache 2.0.
(ns ai.miniforge.dag-executor.session-mount-test
  "The OCI capsule mounts its session files read-only and has a writable
   HOME; host executors and the Kubernetes capsule have no session mount yet.
   The OCI session directory is checked on a real temp directory. No runtime
   or cluster is used."
  (:require
   [ai.miniforge.dag-executor.capsule-paths :as capsule-paths]
   [ai.miniforge.dag-executor.protocols.executor :as proto]
   [ai.miniforge.dag-executor.protocols.impl.host-guarded :as host-guarded]
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli :as oci-cli]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.capsule-git :as oci-git]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.container :as oci-ctr]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :as oci-run]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.image :as oci-image]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.launch :as oci-gate]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.session-files :as sut]
   [ai.miniforge.dag-executor.protocols.impl.unavailable :as unavailable]
   [ai.miniforge.dag-executor.protocols.impl.worktree.executor :as worktree]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.nio.file Files LinkOption)
   (java.nio.file.attribute FileAttribute PosixFilePermissions)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} mode [path]
  (PosixFilePermissions/toString (Files/getPosixFilePermissions (.toPath (io/file path))
                                                                (make-array LinkOption 0))))

(defn- ^{:stratum 0} temp-dir []
  (str (Files/createTempDirectory "session-mount-test" (make-array FileAttribute 0))))

(deftest ^{:stratum 0} test-oci-capsules-get-a-writable-home-and-an-allowed-session-mount
  (testing "given a read-only root → /tmp and HOME are tmpfs, and HOME is set"
    (let [args (vec (oci-ctr/build-runtime-fs-args (descriptor/make-descriptor {:runtime-kind :podman})
                                                   "/workspace" {}))]
      (is (some #(re-matches #"/home/agent:.*" %) args))
      (is (some #(re-matches #"/tmp:.*" %) args))
      (is (= ["-e" "HOME=/home/agent"] (take-last 2 args)))))
  (testing "given Podman, which mounts its mounts.conf's /run/secrets in every container → an empty read-only
            tmpfs over that path; Docker, which mounts none → no tmpfs under /run"
    (doseq [[kind covered] [[:podman ["/run/secrets:ro,nosuid,nodev,noexec,size=1k"]] [:docker []]]]
      (let [args (oci-ctr/build-runtime-fs-args (descriptor/make-descriptor {:runtime-kind kind}) "/workspace" {})]
        (is (= covered (for [[flag value] (partition 2 1 args)
                             :when (and (= "--tmpfs" flag) (str/starts-with? value "/run/"))]
                         value))
            (name kind)))))
  (testing "given the session mount → on the gate's allowlist, so not sent for review"
    (let [config (sut/with-session-mount {:workdir "/workspace"} "/tmp/sessions" "miniforge-task-1")
          r (oci-gate/security-gate-check {:runtime/capabilities #{:rootless}} "img" config
                                          (constantly (str "sha256:" (apply str (repeat 64 \a))))
                                          (constantly {}))]
      (is (:ok? r))
      (is (empty? (get-in r [:data :security/review])))
      (is (= (:mounts config) (get-in r [:data :launch-plan :mounts]))))))

(deftest ^{:stratum 0} test-the-session-mount-reaches-the-run-argv-read-only
  (let [mount {:host-path "/h/miniforge-task-1" :container-path capsule-paths/session-mount :read-only? true}
        rw    {:host-path "/h/w" :container-path "/w" :read-only? false}
        ro    ["-v" (str "/h/miniforge-task-1:" capsule-paths/session-mount ":ro")]]
    (testing "given a trusted plan → each mount's own flag; given an untrusted one → read-only forced"
      (is (= ro (vec (oci-ctr/build-mount-args {:trust-level :trusted :mounts [mount]}))))
      (is (= ["-v" "/h/w:/w"] (vec (oci-ctr/build-mount-args {:trust-level :trusted :mounts [rw]}))))
      (is (= ["-v" "/h/w:/w:ro"] (vec (oci-ctr/build-mount-args {:trust-level :untrusted :mounts [rw]})))))
    (testing "given a plan with the session mount → the run argv carries it read-only"
      (let [argv (atom nil)]
        (with-redefs [oci-run/run-runtime-process (fn [_ args & _] (reset! argv (vec args)) {:exit 0 :out "id\n" :err ""})]
          (oci-ctr/create-container (descriptor/make-descriptor {:runtime-kind :podman}) "miniforge-task-1" "img"
                                    "/workspace" nil nil nil :execution-plan {:trust-level :trusted :mounts [mount]}))
        (is (some #{ro} (partition 2 1 @argv)))))))

(deftest ^{:stratum 0} test-host-executors-have-no-session-mount
  (testing "given a worktree executor → unsupported, for both"
    (let [wt (worktree/create-worktree-executor {:base-path "/nonexistent"})]
      (is (= [:unsupported :unsupported]
             [(get-in (proto/write-session-files! wt "e" "s-1" {}) [:error :code])
              (get-in (proto/remove-session-files! wt "e" "s-1") [:error :code])]))))
  (testing "given an unavailable executor → its selection error, for both"
    (let [u (unavailable/->UnavailableExecutor {:code :no-runtime :message "none"})]
      (is (= [:no-runtime :no-runtime]
             [(get-in (proto/write-session-files! u "e" "s-1" {"a.json" "{}"}) [:error :code])
              (get-in (proto/remove-session-files! u "e" "s-1") [:error :code])]))))
  (testing "given a host-guarded executor → its delegate's answer, for both"
    (let [guarded (host-guarded/->HostGuardedExecutor
                   #_{:clj-kondo/ignore [:missing-protocol-method]}
                   (reify proto/TaskExecutor
                     (write-session-files! [_ env-id session-id files] [:write env-id session-id files])
                     (remove-session-files! [_ env-id session-id] [:remove env-id session-id])))]
      (is (= [:write "e" "s-1" {"a.json" "{}"}] (proto/write-session-files! guarded "e" "s-1" {"a.json" "{}"})))
      (is (= [:remove "e" "s-1"] (proto/remove-session-files! guarded "e" "s-1"))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-oci-session-files-are-readable-not-writable-in-the-capsule
  (let [root (temp-dir)
        config (sut/with-session-mount {:workdir "/workspace"} root "miniforge-task-1")
        host-dir (sut/host-dir root "miniforge-task-1")]
    (testing "given a root → the container's directory is mounted read-only at the session mount"
      (is (= [{:host-path host-dir :container-path capsule-paths/session-mount :read-only? true}]
             (:mounts config)))
      (is (= host-dir (:session-host-dir config))))
    (testing "given no root → no mount"
      (is (= {:workdir "/workspace"} (sut/with-session-mount {:workdir "/workspace"} nil "miniforge-task-1"))))
    (testing "given a container name that is not plain → no directory, though the root's parent exists"
      (is (= [nil nil] (map #(sut/mounted-dir root %) [".." "."]))))
    (testing "given a container that has no session directory → refused"
      (is (= :no-session-mount (get-in (sut/write-files! root "miniforge-task-1" "s-1" {"a.json" "{}"})
                                       [:error :code]))))
    (sut/claim-dir! host-dir)
    (testing "given a container directory that exists → not claimed again"
      (is (thrown? java.nio.file.FileAlreadyExistsException (sut/claim-dir! host-dir))))
    (testing "given files → written readable by all, writable by this user only"
      (is (= {:dir "/run/miniforge-session/s-1"}
             (:data (sut/write-files! root "miniforge-task-1" "s-1" {"a.json" "{}"}))))
      (is (= "{}" (slurp (str host-dir "/s-1/a.json"))))
      (is (= ["rwxr-xr-x" "rwxr-xr-x" "rw-r--r--"]
             (map mode [host-dir (str host-dir "/s-1") (str host-dir "/s-1/a.json")]))))
    (testing "given a session id or file name that is not plain → refused, for writes and removals"
      (doseq [r [(sut/write-files! root "miniforge-task-1" "s-1" {"../x" ""})
                 (sut/write-files! root "miniforge-task-1" "s-1" {"a/b" ""})
                 (sut/write-files! root "miniforge-task-1" ".." {"a.json" "{}"})
                 (sut/write-files! root "miniforge-task-1" "a/b" {"a.json" "{}"})
                 (sut/remove-files! root "miniforge-task-1" "..")]]
        (is (= :invalid-session-files (get-in r [:error :code]))))
      (is (.exists (io/file host-dir "s-1" "a.json")) "nothing under the root was removed"))
    (testing "given a session directory and file made owner-only → written readable by all again"
      (sut/set-mode! (.toPath (io/file host-dir "s-1")) "rwx------")
      (sut/set-mode! (.toPath (io/file host-dir "s-1" "a.json")) "rw-------")
      (sut/write-files! root "miniforge-task-1" "s-1" {"a.json" "{}"})
      (is (= ["rwxr-xr-x" "rw-r--r--"] (map mode [(str host-dir "/s-1") (str host-dir "/s-1/a.json")]))))
    (testing "given removal → the session's directory is gone, the container's kept"
      (sut/remove-files! root "miniforge-task-1" "s-1")
      (is (not (.exists (io/file host-dir "s-1"))))
      (is (.exists (io/file host-dir))))
    (testing "given the container's directory removed between the check and the write → the write fails, nothing made"
      (let [executor (assoc (oci-cli/create-oci-cli-executor {:runtime-kind :podman}) :session-root (delay root))
            released (sut/host-dir root "miniforge-task-2")]
        (sut/claim-dir! released)
        (with-redefs [sut/mounted-dir (fn [r n] (let [d (sut/host-dir r n)] (sut/delete-tree! d) d))]
          (is (= :session-files-failed
                 (get-in (proto/write-session-files! executor "miniforge-task-2" "s-1" {"a.json" "{}"}) [:error :code]))))
        (is (not (.exists (io/file released))))))
    (sut/delete-tree! root))
  (testing "given a new root → readable by all, though a temp directory starts owner-only"
    (let [root (sut/root!)]
      (is (= "rwxr-xr-x" (mode root)))
      (sut/delete-tree! root))))

(deftest ^{:stratum 1} test-an-oci-capsule-that-does-not-start-leaves-no-session-directory
  (let [root (temp-dir)
        executor (assoc (oci-cli/create-oci-cli-executor {:runtime-kind :podman}) :session-root (delay root))
        removed (atom [])
        attempts (atom [])
        gated (atom nil)
        acquire! #(proto/acquire-environment! executor (random-uuid) {:workdir "/workspace" :acquisition-timeout-ms 0})]
    (with-redefs [oci-image/image-exists? (constantly true)
                  oci-image/container-image-digest (constantly nil)
                  ;; Acquisition resolves the digest and reads the image's
                  ;; ENV before the gate; stubbed so no runtime is run.
                  oci-image/resolve-image! (constantly {:digest (str "sha256:" (apply str (repeat 64 "a")))})
                  oci-image/image-env (constantly {})
                  oci-gate/security-gate-check (fn [_ _ config & _]
                                                 (reset! gated config)
                                                 (result/ok {:launch-plan {:mounts (:mounts config)}}))
                  oci-ctr/stop-container (constantly (result/ok {}))
                  oci-ctr/remove-container (fn [_ container] (swap! removed conj container) (result/ok {:released? true}))
                  oci-ctr/remove-attempt-containers (fn [_ attempt & _] (swap! attempts conj attempt) (result/ok {:released? true}))]
      (testing "given a create that fails or throws → its attempt's containers and its directory are removed"
        (with-redefs [oci-ctr/create-container (constantly (result/err :container-create-failed "no"))]
          (is (= :container-create-failed (get-in (acquire!) [:error :code])))
          (is (empty? (.list (io/file root)))))
        (with-redefs [oci-ctr/create-container (fn [& _] (throw (java.io.IOException. "env file")))]
          (is (= :acquire-failed (get-in (acquire!) [:error :code])))
          (is (empty? (.list (io/file root)))))
        (is (= 2 (count (distinct @attempts)))))
      (testing "given a create that fails and its attempt's container not removed → its directory kept"
        (let [launched (atom nil)
              cleaned (atom nil)]
          (with-redefs [oci-ctr/create-container (fn [_ _ _ _ _ _ _ & {:keys [attempt]}]
                                                   (reset! launched attempt)
                                                   (result/err :container-create-failed "start failed"))
                        oci-ctr/remove-attempt-containers (fn [_ attempt & _]
                                                            (reset! cleaned attempt)
                                                            (result/ok {:released? false}))]
            (is (= :container-create-failed (get-in (acquire!) [:error :code])))
            (is (string? @launched))
            (is (= @launched @cleaned) "the attempt removed is the one launched")
            (is (= 1 (count (.list (io/file root)))))
            (run! sut/delete-tree! (.listFiles (io/file root))))))
      (testing "given a create cut off by an interrupt → its attempt's containers removed out of its reach"
        (let [cleanup-interrupted (atom nil)]
          (with-redefs [oci-ctr/create-container (fn [& _]
                                                   (.interrupt (Thread/currentThread))
                                                   (result/err :container-create-failed "interrupted"))
                        oci-ctr/remove-attempt-containers (fn [& _]
                                                            (reset! cleanup-interrupted
                                                                    (.isInterrupted (Thread/currentThread)))
                                                            (result/ok {:released? true}))]
            (let [code (get-in (acquire!) [:error :code])
                  still-interrupted (Thread/interrupted)]
              (is (= :container-create-failed code))
              (is (false? @cleanup-interrupted))
              (is (true? still-interrupted) "the interrupt is kept for the caller")
              (is (empty? (.list (io/file root))))))))
      (testing "given a launch → the gate checks, and the container gets, the read-only session mount"
        (let [launched (atom nil)]
          (with-redefs [oci-ctr/create-container (fn [& args] (reset! launched (last args)) (result/err :stop "stop"))]
            (acquire!)
            (is (= [true] (map :read-only? (:mounts @gated))))
            (is (= (:mounts @gated) (:mounts @launched))))))
      (testing "given a container directory that exists → refused before create, its files kept"
        (let [task-id (random-uuid)
              taken (io/file root (oci-ctr/container-name-for task-id) "s-1")
              created (atom false)]
          (.mkdirs taken)
          (with-redefs [oci-ctr/create-container (fn [& _] (reset! created true) (result/err :stop "stop"))]
            (is (= :acquire-failed (get-in (proto/acquire-environment! executor task-id {:acquisition-timeout-ms 0})
                                           [:error :code])))
            (is (false? @created))
            (is (.isDirectory taken)))
          (sut/delete-tree! (.getParentFile taken))))
      (with-redefs [oci-ctr/create-container (constantly (result/ok {}))]
        (testing "given a bootstrap that fails → the container and its directory are removed"
          (with-redefs [oci-git/bootstrap-workspace! (constantly (result/err :bootstrap-failed "no"))]
            (is (= :bootstrap-failed (get-in (acquire!) [:error :code])))
            (is (= 1 (count @removed)))
            (is (empty? (.list (io/file root))))))
        (testing "given a bootstrap that fails and a container not removed → its directory kept"
          (with-redefs [oci-git/bootstrap-workspace! (constantly (result/err :bootstrap-failed "no"))
                        oci-ctr/remove-container (constantly (result/ok {:released? false}))]
            (is (= :bootstrap-failed (get-in (acquire!) [:error :code])))
            (is (= 1 (count (.list (io/file root)))))
            (run! sut/delete-tree! (.listFiles (io/file root)))))
        (testing "given two started capsules → each its directory, and release removes only its own"
          (with-redefs [oci-git/bootstrap-workspace! (constantly (result/ok {}))]
            (let [env-id (get-in (acquire!) [:data :environment-id])
                  other  (get-in (acquire!) [:data :environment-id])]
              (is (every? #(.isDirectory (io/file root %)) [env-id other]))
              (proto/release-environment! executor env-id)
              (is (not (.exists (io/file root env-id))))
              (is (.isDirectory (io/file root other)))
              (with-redefs [oci-ctr/remove-container (constantly (result/ok {:released? false}))]
                (proto/release-environment! executor other))
              (is (.isDirectory (io/file root other)) "kept while the container is not gone")
              (proto/release-environment! executor other)
              (is (not (.exists (io/file root other)))))))))
    (sut/delete-tree! root)))

(deftest ^{:stratum 1} test-delete-tree-does-not-follow-links
  (let [outside (temp-dir)
        dir (temp-dir)]
    (spit (io/file outside "keep.txt") "x")
    (Files/createSymbolicLink (.toPath (io/file dir "link")) (.toPath (io/file outside))
                              (make-array FileAttribute 0))
    (sut/delete-tree! dir)
    (is (not (.exists (io/file dir))))
    (is (.exists (io/file outside "keep.txt")))
    (sut/delete-tree! outside)))

(deftest ^{:stratum 1} test-a-delete-waits-for-a-write-in-progress
  (testing "given a write in progress → a delete of its container's directory waits, then removes it all"
    (let [root (temp-dir)
          container (sut/host-dir root "miniforge-task-1")
          entered (promise)
          proceed (promise)
          create-dir! sut/create-dir!]
      (sut/claim-dir! container)
      (with-redefs [sut/create-dir! (fn [d] (deliver entered true) (deref proceed 5000 nil) (create-dir! d))]
        (let [write (future (sut/write-files! root "miniforge-task-1" "s-1" {"a.json" "{}"}))
              _ (deref entered 5000 nil)
              delete (future (sut/delete-tree! container))]
          (Thread/sleep 200)
          (is (not (realized? delete)) "the delete waits for the write")
          (deliver proceed true)
          (is (:ok? (deref write 5000 nil)))
          (is (nil? (deref delete 5000 :timeout)))
          (is (not (.exists (io/file container))))))
      (sut/delete-tree! root))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.dag-executor.session-mount-test)
  :leave-this-here)
