;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.dag-executor.protocols.impl.kubernetes-job-resources
  "Project legacy resource and environment values without dispatching provider requests,
   and the values every capsule Pod's containers share."
  (:require [ai.miniforge.dag-executor.capsule-paths :as capsule-paths]
            [ai.miniforge.dag-executor.protocols.impl.kubernetes-defaults :as defaults]
            [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
            [ai.miniforge.dag-executor.result :as result]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} capsule-uid
  "The user and group the capsule's containers run as by default (the
   pod's securityContext); the session writer runs as `writer-uid`."
  1000)

(def ^{:stratum 0} container-security
  "Each capsule container's securityContext: not root, a read-only root
   filesystem, no privilege escalation, no capabilities."
  {:runAsNonRoot true
   :readOnlyRootFilesystem true
   :allowPrivilegeEscalation false
   :capabilities {:drop ["ALL"]}})

(def ^{:stratum 0} keep-alive
  "Keeps a capsule container running until it is told to stop."
  ["sh" "-c" "trap 'exit 0' TERM; sleep infinity & wait"])

(def ^{:stratum 0} writer-uid
  "The session writer's user and group. Not the task's, so the task's
   processes cannot reach the writer's even in a shared PID namespace."
  1001)

(def ^{:stratum 0} git-config-script
  "Run in HOME by the `git-config` init container before the task starts:
   the global git config the shipped images set for root (identity,
   default branch), which uid 1000 cannot read. An image without git (the
   packaged default, alpine) gets none and still starts."
  (str "command -v git >/dev/null || exit 0"
       "; git config --global user.email miniforge@miniforge.ai"
       " && git config --global user.name 'Miniforge Task Runner'"
       " && git config --global init.defaultBranch main"))

(def ^{:stratum 0} session-writer
  "The container that writes the session files the task container mounts
   read-only (`write-session-files!`)."
  "session-writer")

(def ^{:stratum 0} write-session-file-script
  "POSIX sh, run as `sh -c <script> sh <dir> <name>`: stdin to <dir>/<name>,
   the directory mode 0755 and the file 0644 whatever the runtime's umask."
  "umask 022 && mkdir -p \"$1\" && cat > \"$1/$2\"")

(defn ^{:stratum 0} default-workdir
  "Preserve the legacy working directory from packaged defaults."
  []
  (:workdir (defaults/data)))

(defn ^{:stratum 0} build-env-vars
  "Use Kubernetes name/value entries, stringifying values as the old executor did."
  [env-map]
  (mapv (fn [[key value]] {:name (name key)
                           :value (str value)}) env-map))

(defn- ^{:stratum 0} project-resource [{:keys [memory cpu]}]
  (cond-> {}
    memory (assoc :memory memory)
    cpu (assoc :cpu (str cpu))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} workdir-segments
  "The segments of `workdir` (nil: the default), a POSIX path in the
   container whatever this host's file system: empty and `.` segments
   dropped, `..` applied. nil when it does not start with `/`, or a `..`
   goes above the root."
  [workdir]
  (let [path (str (or workdir (default-workdir)))]
    (when (str/starts-with? path "/")
      (reduce (fn [segments segment]
                (case segment
                  ("" ".") segments
                  ".." (if (seq segments) (pop segments) (reduced nil))
                  (conj segments segment)))
              [] (str/split path #"/")))))

(def ^{:stratum 1} pod-containers
  "The Pod's containers acquisition waits for and admits only when both are
   ready: `kubectl exec` and `cp` reach `task`, the session files go through
   the writer. A Running Pod need not have both running."
  #{"task" session-writer})

(defn ^{:stratum 1} build-resource-spec
  "Merge legacy defaults, keep memory/CPU only, and stringify truthy CPU values."
  [resources]
  (let [defaults (:resources (defaults/data))
        merged (merge-with merge defaults resources)]
    (update-vals (select-keys merged [:limits :requests]) project-resource)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} capsule-workdir
  "`workdir` (nil: the default) normalized (`workdir-segments`), or nil."
  [workdir]
  (some->> (workdir-segments workdir) (str/join "/") (str "/")))

(defn ^{:stratum 2} workdir-refusal
  "The failed result for a `workdir` the workspace volume cannot be mounted
   at, or nil: a relative path, one of the capsule's own mounts (/tmp, HOME,
   the session mount) or a directory above one (two mounts at one path, or
   a mount point hidden by the volume), or a path under the read-only
   session mount. Compared as segments (`workdir-segments`). nil `workdir`
   is the default."
  [workdir]
  (let [segments (workdir-segments workdir)
        mounts ["/tmp" capsule-paths/home capsule-paths/session-mount]
        prefix? (fn [a b] (and (<= (count a) (count b)) (= a (subvec b 0 (count a)))))]
    (when (or (nil? segments)
              (some #(prefix? segments (workdir-segments %)) mounts)
              (prefix? (workdir-segments capsule-paths/session-mount) segments))
      (result/err :workdir-refused (messages/t :kubernetes/workdir-refused
                                               {:workdir workdir :mounts (str/join ", " mounts)})))))

(comment (build-resource-spec nil))
