;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under Apache 2.0.
(ns ai.miniforge.dag-executor.kubernetes-pod-images-test
  "The shipped task images still work under the Kubernetes capsule's task
   container: its user, read-only root, dropped capabilities, emptyDir
   mounts (root-owned, as a kubelet makes them), env and working directory,
   all read from `build-job-spec`. Podman stands in for the cluster: no kind
   cluster is used. Runs only where Podman and each image are already
   present: it never pulls or builds an image."
  (:require
   [ai.miniforge.dag-executor.capsule-paths :as capsule-paths]
   [ai.miniforge.dag-executor.protocols.impl.kubernetes :as kubernetes]
   [ai.miniforge.dag-executor.protocols.impl.kubernetes-defaults :as defaults]
   [ai.miniforge.dag-executor.protocols.impl.runtime.deadline :as deadline]
   [ai.miniforge.dag-executor.protocols.impl.runtime.deadline-command :as command]
   [ai.miniforge.dag-executor.protocols.impl.runtime.images :as images]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} podman
  "The podman executable: MINIFORGE_TEST_PODMAN, else a usual install path."
  []
  (or (System/getenv "MINIFORGE_TEST_PODMAN")
      (some #(when (.canExecute (io/file %)) %)
            ["/opt/podman/bin/podman" "/usr/bin/podman" "/usr/local/bin/podman" "/opt/homebrew/bin/podman"])))

(defn- ^{:stratum 0} probe
  "Run in the task container: the init container's `init-script` (in K8s a
   container of its own on the same HOME volume), then the steps a task
   takes, each printing its exit."
  [init-script]
  (str/join "\n"
            ["s() { name=$1; shift; \"$@\" >/dev/null 2>&1; echo \"$name=$?\"; }"
             (str "s git-config sh -c '" (str/replace init-script "'" "'\\''") "'")
             "s root-write touch /x"
             "s scratch-write touch /tmp/x \"$HOME/x\""
             "s session-write touch /run/miniforge-session/x"
             "s bare git init -q --bare /tmp/origin.git"
             "s clone git clone -q /tmp/origin.git ."
             "echo x > f"
             "s add git add -A"
             "s status git status --porcelain"
             "s commit git -c commit.gpgsign=false commit -qm x"
             "for t in claude codex; do s $t $t --version; done"]))

(defn- ^{:stratum 0} task-container [spec]
  (some #(when (= "task" (:name %)) %) (get-in spec [:spec :template :spec :containers])))

(defn- ^{:stratum 0} present?
  "True when `image` is in Podman's local store. A Podman that does not
   answer within 30 s counts as absent, so the test skips, not hangs."
  [executable image]
  (= 0 (:exit (command/run! (deadline/after-ms 30000) [executable "image" "exists" image]))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-args
  "podman run arguments for the pod spec's task container."
  [spec image]
  (let [pod (get-in spec [:spec :template :spec])
        c (task-container spec)
        sc (:securityContext c)
        empty-dirs (into #{} (comp (filter :emptyDir) (map :name)) (:volumes pod))]
    (concat ["run" "--rm" "-i" "--init" "--pull=never" "--network=none"
             "--user" (str (get-in pod [:securityContext :runAsUser]) ":" (get-in pod [:securityContext :runAsGroup]))
             "-w" (:workingDir c)]
            (when (:readOnlyRootFilesystem sc) ["--read-only"])
            (when (false? (:allowPrivilegeEscalation sc)) ["--security-opt=no-new-privileges"])
            (mapcat #(vector (str "--cap-drop=" %)) (get-in sc [:capabilities :drop]))
            (mapcat (fn [{:keys [name mountPath readOnly]}]
                      (when (empty-dirs name)
                        ["--tmpfs" (str mountPath ":mode=1777" (when readOnly ",ro"))]))
                    (:volumeMounts c))
            (mapcat (fn [{:keys [name value]}] ["-e" (str name "=" value)]) (:env c))
            [image "sh" "-s"])))

(deftest ^{:stratum 1} test-the-git-config-init-container-starts-in-an-image-without-git
  (let [executable (podman)
        image (:image (defaults/data))]
    (if-not (and executable (present? executable image))
      (println "SKIP kubernetes-pod-images-test: podman or" image "is not present")
      (testing (str "given the packaged default image " image ", which has no git → the init container exits 0")
        (let [init (first (get-in (kubernetes/build-job-spec "job-1" "capsules" image "/workspace" {}
                                                             {:resources/timeout-seconds 60} "task-1")
                                  [:spec :template :spec :initContainers]))
              r (apply shell/sh executable "run" "--rm" "--pull=never" "--network=none" "--user" "1000:1000"
                       "--read-only" "--tmpfs" (str capsule-paths/home ":mode=1777") "-e" (str "HOME=" capsule-paths/home)
                       image (:command init))]
          (is (zero? (:exit r)) (:err r)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-shipped-images-run-a-task-under-the-pod-spec
  (let [executable (podman)]
    (doseq [image (map images/image [:minimal :clojure])]
      (if-not (and executable (present? executable image))
        (println "SKIP kubernetes-pod-images-test: podman or" image "is not present")
        (testing (str "given " image " under the task container's settings")
          (let [spec (kubernetes/build-job-spec "job-1" "capsules" image "/workspace" {}
                                                {:resources/timeout-seconds 60} "task-1")
                init (first (get-in spec [:spec :template :spec :initContainers]))
                r (apply shell/sh executable (concat (run-args spec image) [:in (probe (last (:command init)))]))
                steps (into {} (keep #(some-> (re-matches #"([a-z-]+)=(\d+)" %) rest vec)) (str/split-lines (:out r)))
                exit-of #(some-> (get steps %) parse-long)]
            (is (zero? (:exit r)) (:err r))
            (testing "→ the root and the session mount are read-only; /tmp and HOME are writable"
              (is (pos? (exit-of "root-write")))
              (is (pos? (exit-of "session-write")))
              (is (zero? (exit-of "scratch-write"))))
            (testing "→ the init container writes the git config; git clones into the workdir, adds, reads status and commits with it"
              (is (= {"git-config" 0 "bare" 0 "clone" 0 "add" 0 "status" 0 "commit" 0}
                     (into {} (map (juxt identity exit-of)) ["git-config" "bare" "clone" "add" "status" "commit"]))))
            (testing "→ the agent CLIs start"
              (is (= {"claude" 0 "codex" 0} (into {} (map (juxt identity exit-of)) ["claude" "codex"]))))))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.dag-executor.kubernetes-pod-images-test)
  :leave-this-here)
