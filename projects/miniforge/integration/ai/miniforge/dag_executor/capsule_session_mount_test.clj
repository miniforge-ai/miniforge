;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under Apache 2.0.
(ns ai.miniforge.dag-executor.capsule-session-mount-test
  "A real Podman capsule, acquired by the OCI executor, reads its session
   files and cannot change them; it runs as uid 1000 on a read-only root
   with writable /tmp and HOME. Runs only where Podman and the minimal task
   image are already present: it never pulls or builds an image."
  (:require
   [ai.miniforge.dag-executor.protocols.executor :as proto]
   [ai.miniforge.dag-executor.protocols.impl.runtime.images :as images]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli :as oci-cli]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :as process]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.session-files :as session-files]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} image
  "The minimal task image (`runtime/images.edn` :minimal, built from
   `Dockerfile.task-runner`), used only when it is already present."
  (images/image :minimal))

(defn- ^{:stratum 0} podman
  "The podman executable: MINIFORGE_TEST_PODMAN, else a usual install path."
  []
  (or (System/getenv "MINIFORGE_TEST_PODMAN")
      (some #(when (.canExecute (io/file %)) %)
            ["/opt/podman/bin/podman" "/usr/bin/podman" "/usr/local/bin/podman" "/opt/homebrew/bin/podman"])))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} image-present?
  "True when podman has the image; false, so the test skips, when it does
   not answer within 30 s."
  [executable]
  (let [{:keys [descriptor]} (oci-cli/create-oci-cli-executor {:runtime-kind :podman :executable executable})]
    (zero? (:exit (process/run-runtime-timed 30000 descriptor "image" "exists" image)))))

(defn- ^{:stratum 1} check-capsule [executable]
  (let [executor (oci-cli/create-oci-cli-executor {:runtime-kind :podman :executable executable :image image})
        task-id (random-uuid)
        ;; :trusted, so the mount is read-only by its own flag: an
        ;; :untrusted capsule gets every mount read-only regardless.
        acquired (proto/acquire-environment! executor task-id {:workdir "/workspace" :trust-level :trusted})
        env-id (get-in acquired [:data :environment-id])
        sh! (fn [cmd] (:data (proto/execute! executor env-id ["sh" "-c" cmd] {:timeout-ms 30000})))]
    (when (is (:ok? acquired) (pr-str acquired))
      (try
        (is (:ok? (proto/write-session-files! executor env-id "s-1" {"settings.json" "{\"hooks\":1}"})))
        (testing "given a session file written after start → the task user reads it"
          (is (= "{\"hooks\":1}" (:stdout (sh! "cat /run/miniforge-session/s-1/settings.json")))))
        (testing "given the mount → read-only, not only unwritable by the task user"
          (is (str/starts-with? (:stdout (sh! "awk '$2 == \"/run/miniforge-session\" {print $4}' /proc/mounts"))
                                "ro")))
        (testing "and cannot change it, remove it or add a file"
          (doseq [cmd ["echo x > /run/miniforge-session/s-1/settings.json"
                       "rm /run/miniforge-session/s-1/settings.json"
                       "touch /run/miniforge-session/s-1/other.json"]]
            (is (pos? (:exit-code (sh! cmd))) cmd)))
        (testing "given a second acquisition of the same task → its own capsule under another name, the first's files kept"
          (let [second-acquired (proto/acquire-environment! executor task-id {:workdir "/workspace" :trust-level :trusted})
                second-id       (get-in second-acquired [:data :environment-id])]
            (try
              (is (:ok? second-acquired) (pr-str second-acquired))
              (is (some? second-id))
              (is (not= env-id second-id))
              (is (= "{\"hooks\":1}" (:stdout (sh! "cat /run/miniforge-session/s-1/settings.json"))))
              (finally
                (when second-id
                  (is (:ok? (proto/release-environment! executor second-id))))))))
        (testing "given the capsule → uid 1000, a read-only root, writable /tmp and HOME"
          (is (= "1000" (str/trim (:stdout (sh! "id -u")))))
          (is (pos? (:exit-code (sh! "touch /x"))))
          (is (zero? (:exit-code (sh! "test \"$HOME\" = /home/agent && touch /tmp/x \"$HOME/x\"")))))
        (testing "given removal → the session's files are gone, on the host and in the capsule"
          (is (:ok? (proto/remove-session-files! executor env-id "s-1")))
          (is (not (.exists (io/file (session-files/host-dir @(:session-root executor) env-id) "s-1"))))
          ;; Not `test -e` on the directory: podman machine's virtiofs (macOS)
          ;; keeps a removed directory's entry cached in the VM, while its
          ;; listing and its files are gone at once.
          (is (= "" (:stdout (sh! "ls -A /run/miniforge-session"))))
          (is (pos? (:exit-code (sh! "test -e /run/miniforge-session/s-1/settings.json")))))
        (finally
          (proto/release-environment! executor env-id)))
      (testing "given release → the host session directory is removed"
        (is (not (.exists (io/file (session-files/host-dir @(:session-root executor) env-id)))))))
    (session-files/delete-tree! @(:session-root executor))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-podman-capsule-reads-its-session-files-and-cannot-change-them
  (let [executable (podman)]
    (if (and executable (image-present? executable))
      (check-capsule executable)
      (println "SKIP capsule-session-mount-test: podman or" image "is not present"))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.dag-executor.capsule-session-mount-test)
  :leave-this-here)
