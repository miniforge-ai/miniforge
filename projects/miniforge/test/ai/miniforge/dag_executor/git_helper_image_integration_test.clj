;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.dag-executor.git-helper-image-integration-test
  "On a real Podman, the git helper launched from the image
   Dockerfile.git-helper builds (images.edn :git-helper): how it runs,
   what the image holds and its sidecar label, what is mounted in it,
   and that its git refuses a crafted bundle. The mount check is exact outside /proc, /sys and /dev
   and only requires each other mount point to sit under one of them,
   since the points the runtime mounts and masks there vary by host
   (`kernel-mount-roots`). It runs only where Podman answers, the helper
   image is local and the runtime is qualified for the helper's network
   (`network/check-isolated`), as `launch!` requires; a host that is not
   is `git-helper-runtime-version-test`'s. A host without the image, as
   in CI, makes no call past those checks and asserts nothing. `launch!`
   builds the image from its Dockerfile and runs the id that build wrote.
   Every build runs with `--network=none` and `--pull=never`
   (`offline-build`), so the build reuses the base and the layers the
   local image was built with and reaches no network; one that cannot
   fails the test. The launch keeps its built id in a cache of its own,
   so each run of the test builds. The test removes the
   helper it launches."
  (:require
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.images :as images]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-image :as gateway-image]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.git-helper :as git-helper]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.git-helper-settings :as helper-settings]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.image :as oci-img]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.network :as network]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :as oci-run]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} podman (descriptor/make-descriptor {:runtime-kind :podman}))

(def ^{:stratum 0} runtime-timeout-ms 60000)

(def ^{:stratum 0} offline-message
  "Why a launch whose build failed offline failed, and the remedy."
  (str "the helper image's build could not finish with --network=none --pull=never: the local image's base or "
       "build layers are gone. "
       "Rebuild the helper image with network, then rerun this test: "))

(def ^{:stratum 0} confinement
  "A `podman inspect --format` template for a running helper's user, root,
   ipc and pid namespaces, capabilities, security options, mounts and
   networks."
  (str "user={{.Config.User}} ro={{.HostConfig.ReadonlyRootfs}} ipc={{.HostConfig.IpcMode}} "
       "pid={{.HostConfig.PidMode}} caps={{.EffectiveCaps}} opts={{.HostConfig.SecurityOpt}} "
       "mounts={{len .Mounts}} nets={{range $k, $v := .NetworkSettings.Networks}}{{$k}} {{end}}"))

(def ^{:stratum 0} bundle-script
  "Makes three bundles in /tmp, each of one branch: good, a plain commit;
   dotgit, a commit whose tree has an entry named .git; noemail, a commit
   whose author has no email. Fetches each into a new bare repository with
   transfer.fsckObjects, and prints `<branch> <exit> <fsck message ids> <refs
   fetched>` for each, the ids those git's fetch printed (`-` for none). A
   step other than the fetch that fails ends the script nonzero."
  (str/join "\n"
            ["export GIT_CONFIG_NOSYSTEM=1 GIT_CONFIG_GLOBAL=/dev/null"
             "d=$(mktemp -d /tmp/bundles.XXXXXX) && cd \"$d\" && git init -q src && cd src || exit 1"
             "blob=$(echo x | git hash-object -w --stdin)"
             "empty=$(git hash-object -t tree -w --stdin </dev/null)"
             "good=$(echo m | git -c user.email=t@t -c user.name=t commit-tree \"$empty\")"
             "tree=$(printf '100644 blob %s\\t.git\\n' \"$blob\" | git mktree)"
             "dotgit=$(echo m | git -c user.email=t@t -c user.name=t commit-tree \"$tree\")"
             (str "noemail=$(printf 'tree %s\\nauthor noemail 1 +0000\\ncommitter t <t@t> 1 +0000\\n\\nm\\n' \"$empty\""
                  " | git hash-object -t commit --literally -w --stdin)")
             "git update-ref refs/heads/good \"$good\" && git update-ref refs/heads/dotgit \"$dotgit\" || exit 1"
             "git update-ref refs/heads/noemail \"$noemail\" || exit 1"
             "for b in good dotgit noemail; do git bundle create -q ../$b.bundle refs/heads/$b || exit 1; done"
             "cd .."
             "for b in good dotgit noemail; do"
             "  git init -q --bare --template= dst-$b.git || exit 1"
             (str "  err=$(git -C dst-$b.git -c transfer.fsckObjects=true -c protocol.allow=never"
                  " -c protocol.file.allow=always fetch -q \"$d/$b.bundle\" refs/heads/$b:refs/heads/$b 2>&1 >/dev/null)")
             "  x=$?"
             "  ids=$(printf '%s\\n' \"$err\" | grep -oE 'hasDotgit|missingEmail' | sort -u | tr '\\n' ,)"
             "  refs=$(git -C dst-$b.git for-each-ref --format='%(refname)') || exit 1"
             "  echo \"$b $x ${ids:--} $refs\""
             "done"]))

(def ^{:stratum 0} write-probe
  "Tries a write in each path the helper should not write, then in /tmp,
   and prints each path the write reached."
  (str "for d in / /etc /run /var/tmp /dev /dev/shm /tmp; do "
       "if ( : > \"$d/.mf-write-probe\" ) 2>/dev/null; then echo \"$d\"; fi; done"))

(def ^{:stratum 0} kernel-mount-roots
  "Where the runtime mounts the kernel's file systems and masks parts of
   them, which differs by host (an SELinux host has /sys/fs/selinux)."
  #{"/proc" "/sys" "/dev"})

(def ^{:stratum 0} expected-mount-points
  "The helper's mount points outside `kernel-mount-roots`: its root, the
   files the runtime writes for its network and itself, the empty
   /run/secrets that covers mounts.conf's default line, and /tmp."
  #{"/" "/etc/hostname" "/etc/hosts" "/etc/resolv.conf" "/run/.containerenv" "/run/secrets" "/tmp"})

(defn- ^{:stratum 0} mount-points
  "The mount points of a /proc/self/mountinfo text, its fifth field."
  [mountinfo]
  (set (keep #(get (str/split (str/trim %) #" ") 4) (str/split-lines (str mountinfo)))))

(defn- ^{:stratum 0} fetched
  "{branch [exit ids refs]} from `bundle-script`'s output OUT."
  [out]
  (into {} (for [line (str/split-lines (str out))
                 :let [[branch exit ids refs] (str/split (str/trim line) #" " 4)]]
             [branch [exit ids (str refs)]])))

(defn- ^{:stratum 0} offline-build
  "`run-runtime-timed` RUN with `--network=none` and `--pull=never` added
   to a `build`, so neither a RUN step nor the base image reaches the
   network. Each build's argv, as run, is added to BUILDS."
  [run builds]
  (fn [timeout-ms descriptor & [command & more :as argv]]
    (if (= "build" command)
      (let [offline (into ["build" "--network=none" "--pull=never"] more)]
        (swap! builds conj offline)
        (apply run timeout-ms descriptor offline))
      (apply run timeout-ms descriptor argv))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} kernel-mount?
  "True when mount point P is one of `kernel-mount-roots` or under one."
  [p]
  (some #(or (= % p) (str/starts-with? p (str % "/"))) kernel-mount-roots))

(defn- ^{:stratum 1} runtime
  [& argv]
  (apply oci-run/run-runtime-timed runtime-timeout-ms podman argv))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} test-the-built-helper-runs-confined-and-its-git-refuses-crafted-bundles
  (when (and (zero? (:exit (runtime "image" "exists" (images/image :git-helper))))
             (result/ok? (network/check-isolated podman (network/runtime-facts podman))))
    (let [attempt  (str (random-uuid))
          builds   (atom [])
          kept     (atom {})
          launched (with-redefs [oci-run/run-runtime-timed (offline-build oci-run/run-runtime-timed builds)
                                 gateway-image/built-ids   kept
                                 gateway-image/builds      (atom {})]
                     (git-helper/launch! podman (str "mf-helper-it-" (subs attempt 0 8)) attempt
                                         (+ (System/currentTimeMillis) 600000)
                                         (config/load-config-resource helper-settings/resource-path)))
          helper   (:data launched)
          exec     (fn [& argv] (apply runtime "exec" (:container helper) argv))]
      (try
        (is (result/ok? launched)
            (cond->> (pr-str (:error launched))
              (= :git-helper/image-build-failed (get-in launched [:error :code])) (str offline-message)))
        (testing "given the launch → it built the image once, with --network=none and --pull=never"
          (is (= [true] (map #(every? (set %) ["--network=none" "--pull=never"]) @builds)) (pr-str @builds)))
        (testing "given the built helper image → its inspect shows the sidecar label"
          (is (= "git-helper" (:sidecar (oci-img/image-identity podman (images/image :git-helper))))))
        (when (result/ok? launched)
          (testing "given the running helper → it runs the image id this process's build wrote, which carries the
                    helper's tag"
            (let [built (some (fn [[[image-key kind executable] v]]
                                (when (= [:git-helper :podman (descriptor/executable podman)] [image-key kind executable])
                                  (:image v)))
                              @kept)]
              (is (some? built))
              (is (= (str/replace (str built) #"^sha256:" "")
                     (str/replace (str/trim (:out (runtime "inspect" "--format" "{{.Image}}" (:container helper))))
                                  #"^sha256:" "")))
              (is (= built (:digest (oci-img/image-identity podman (images/image :git-helper)))))))
          (testing "given the running helper → uid 10001, no capability, a read-only root, no ipc, a private
                    pid namespace, no-new-privileges, no mount, and only its own network"
            (is (= (str "user=10001:10001 ro=true ipc=none pid=private caps=[] opts=[no-new-privileges] "
                        "mounts=0 nets=" (:network helper))
                   (str/trim (:out (runtime "inspect" "--format" confinement (:container helper)))))))
          (testing "given the helper's mount table → outside /proc, /sys and /dev exactly its root, the runtime's
                    network and container files, an empty /run/secrets and /tmp, so no mounts.conf line adds a path"
            (let [points (mount-points (:out (exec "cat" "/proc/self/mountinfo")))]
              (is (= expected-mount-points (set (remove kernel-mount? points))) (pr-str (sort points))))
            (let [listing (exec "ls" "-A" "/run/secrets")]
              (is (= [0 ""] [(:exit listing) (str/trim (str (:out listing)))]) (pr-str listing))))
          (testing "given a write in /, /etc, /run, /var/tmp, /dev, /dev/shm and /tmp, as the helper's user →
                    only /tmp's is made"
            (is (= "/tmp" (str/trim (:out (exec "sh" "-c" write-probe))))))
          (testing "given ssh as the helper's user, which needs a passwd entry → its account is git-helper,
                    and ssh reads its options with no config file"
            (is (= "git-helper" (str/trim (:out (exec "id" "-un")))))
            (is (zero? (:exit (exec "ssh" "-G" "-F" "/dev/null" "example.invalid")))))
          (testing "given the image → git 2.56.1, gh and ssh, and no curl, which only its build stage installs"
            (is (= "git version 2.56.1" (str/trim (:out (exec "git" "--version")))))
            (is (zero? (:exit (exec "gh" "--version"))))
            (let [packages (set (str/split-lines (:out (exec "apk" "info"))))]
              (is (every? packages ["git" "openssh-client-default" "ca-certificates"]))
              (is (not (contains? packages "curl")))))
          (testing "given a bundle with a tree entry named .git, or a commit whose author has no email → the
                    fetch fails on git's object check, naming hasDotgit or missingEmail, and fetches nothing; a
                    plain bundle fetches its branch"
            (let [out (exec "sh" "-c" bundle-script)
                  r   (fetched (:out out))]
              (is (zero? (:exit out)) (pr-str out))
              (is (= ["0" "-" "refs/heads/good"] (get r "good")) (pr-str r))
              (doseq [[b id] [["dotgit" "hasDotgit,"] ["noemail" "missingEmail,"]]]
                (is (not= "0" (first (get r b))) (pr-str r))
                (is (= id (second (get r b))) (pr-str r))
                (is (= "" (nth (get r b) 2)) (pr-str r))))))
        (finally
          (when helper
            (let [removed (git-helper/remove! podman helper)]
              (is (true? (get-in removed [:data :released?])) (pr-str removed)))))))))
