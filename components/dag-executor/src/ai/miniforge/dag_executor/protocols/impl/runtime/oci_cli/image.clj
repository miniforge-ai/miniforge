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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.image
  "Task-runner images for the OCI-CLI executor: digests, existence, pull and
   build. Task images are built here and never pulled: each process builds
   each task image it runs, and runs it by the id it built."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.images :as images]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.env
    :refer [env-inspect-format parse-inspected-env]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process
    :refer [run-runtime]]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.java.io]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]])
  (:import
   [java.io File]
   [java.nio.file Files OpenOption]
   [java.nio.file.attribute FileAttribute]
   [java.security MessageDigest]))

;------------------------------------------------------------------------------ Layer 0

;; Resource paths for Dockerfiles (for documentation/building images).
;; The Dockerfile syntax is OCI-standard; "docker/" in the resource path is
;; historical and stays unchanged in Phase 1.
(def ^{:stratum 0} dockerfile-resources
  {:minimal "executor/docker/Dockerfile.task-runner"
   :clojure "executor/docker/Dockerfile.task-runner-clojure"})

(defn- ^{:stratum 0} normalize-image-id
  "Normalize a runtime-printed image ID to the `sha256:<64hex>` digest form.
   Docker prints IDs as `sha256:<hex>`; Podman prints the bare `<hex>`. The
   digest gate and the evidence record both expect the prefixed form."
  [id]
  (when-let [id (some-> id str/trim not-empty)]
    (let [id (str/lower-case id)]
      (if (re-matches #"^[a-f0-9]{64}$" id)
        (str "sha256:" id)
        id))))

;; ============================================================================
;; Image Management
;; ============================================================================
(defonce ^{:stratum 0} ^:private built-task-images
  ;; [descriptor image-key context-sha256] -> the id of the image this
  ;; process built for it (`ensure-task-image!`).
  (atom {}))

(defonce ^{:stratum 0} ^:private task-image-builds
  ;; The same key -> a promise of the result of the check or build running
  ;; for it now (`run-once-per-key!`).
  (atom {}))

(defn ^{:stratum 0} run-once-per-key!
  "The value of `(f)`, run for `k` by one caller at a time: while one caller
   runs it, others with the same key wait for its value (`in-flight` holds
   a promise of it per key) instead of running `f`. The value is not kept
   after the run, so a later caller runs `f` again. When `f` throws, or the
   running caller's thread is interrupted, a waiter runs `f` itself rather
   than return a value another caller's cancellation cut short. The run's
   entry is removed before its waiters are told it was abandoned, so a
   waiter that tries again finds no entry or another caller's."
  [in-flight k f]
  (let [mine     (promise)
        [before] (swap-vals! in-flight (fn [runs] (if (contains? runs k) runs (assoc runs k mine))))]
    (if-let [theirs (get before k)]
      (let [value @theirs]
        (if (= ::abandoned value) (recur in-flight k f) value))
      (try
        (let [value (f)]
          (when-not (.isInterrupted (Thread/currentThread))
            (deliver mine value))
          value)
        (finally
          (swap! in-flight (fn [runs] (if (identical? (get runs k) mine) (dissoc runs k) runs)))
          (deliver mine ::abandoned))))))

(defn ^{:stratum 0} build-context
  "The build context `build-image!` sends for Dockerfile resource
   `resource-path`, read into memory once: {:dockerfile name :files
   [[relative-path bytes] ...]}, each file under the Dockerfile's directory
   in path order, and :dockerfile the Dockerfile's path among them. A
   Dockerfile in a JAR is a context of that one file, named Dockerfile, as
   `find-dockerfile-path` extracts it. nil when there is no such
   Dockerfile."
  [resource-path]
  (let [resource (clojure.java.io/resource resource-path)
        file     (if resource
                   (when (= "file" (.getScheme (.toURI resource))) (clojure.java.io/file (.toURI resource)))
                   (let [f (clojure.java.io/file resource-path)] (when (.exists f) f)))]
    (cond
      file     (let [dir (.toPath (.getParentFile (.getAbsoluteFile ^File file)))]
                 {:dockerfile (.getName ^File file)
                  :files      (->> (file-seq (.toFile dir))
                                   (filter #(.isFile ^File %))
                                   (map (fn [^File f] [(str (.relativize dir (.toPath f)))
                                                       (Files/readAllBytes (.toPath f))]))
                                   (sort-by first)
                                   vec)})
      resource {:dockerfile "Dockerfile"
                :files      [["Dockerfile" (with-open [in (clojure.java.io/input-stream resource)]
                                             (.readAllBytes in))]]}
      :else    nil)))

(defn ^{:stratum 0} context-sha256
  "The sha256, as hex, of build context `context` (`build-context`): each
   file by relative path, length and content, in path order. nil for no
   context."
  [context]
  (when (seq (:files context))
    (let [md (MessageDigest/getInstance "SHA-256")]
      (doseq [[path ^bytes content] (:files context)]
        (.update md (.getBytes (str path "\u0000" (alength content) "\u0000") "UTF-8"))
        (.update md content))
      (format "%064x" (BigInteger. 1 (.digest md))))))

(defn ^{:stratum 0} write-context!
  "Write build context `context` into a new temp directory, so a build
   sends the bytes its key was hashed from even if the bundled files change
   meanwhile. Returns the Dockerfile's path there."
  [{:keys [dockerfile files]}]
  (let [dir (Files/createTempDirectory "miniforge-build-context-" (make-array FileAttribute 0))]
    (doseq [[path ^bytes content] files]
      (let [target (.resolve dir ^String path)]
        (Files/createDirectories (.getParent target) (make-array FileAttribute 0))
        (Files/write target content ^"[Ljava.nio.file.OpenOption;" (make-array OpenOption 0))))
    (str (.resolve dir ^String dockerfile))))

(defn ^{:stratum 0} delete-context!
  "Delete the temp directory `write-context!` wrote Dockerfile `dockerfile`
   into."
  [dockerfile]
  (run! #(.delete ^File %) (reverse (file-seq (.getParentFile (File. ^String dockerfile))))))

(def ^{:stratum 0} task-runner-images
  "Pre-defined task runner images that can be built from bundled Dockerfiles.
   Sourced from `runtime/images.edn` so image references stay
   configuration-not-code. Resolved at namespace load and exposed as a map
   for callers that expect map semantics."
  (images/task-runner-images))

(defn ^{:stratum 0} find-dockerfile-path
  "Find the Dockerfile resource on the classpath or filesystem.
   Returns absolute path to the Dockerfile. `build-image!` sends the
   Dockerfile's directory as the build context, so a Dockerfile inside a JAR
   is extracted into a fresh directory of its own: the system temp directory
   would send every file in it (other processes' files, env files) to the
   runtime."
  [resource-path]
  (let [resource (clojure.java.io/resource resource-path)]
    (cond
      ;; Direct file on classpath
      (and resource (= "file" (.getScheme (.toURI resource))))
      (.getAbsolutePath (clojure.java.io/file (.toURI resource)))

      ;; Resource in JAR — extract into an otherwise empty temp directory
      resource
      (let [dir       (.toFile (java.nio.file.Files/createTempDirectory
                                "miniforge-dockerfile-"
                                (make-array java.nio.file.attribute.FileAttribute 0)))
            temp-file (clojure.java.io/file dir "Dockerfile")]
        ;; deleteOnExit runs in reverse order: the file, then its directory.
        (.deleteOnExit dir)
        (.deleteOnExit temp-file)
        (with-open [in (clojure.java.io/input-stream resource)]
          (clojure.java.io/copy in temp-file))
        (.getAbsolutePath temp-file))

      ;; Try as direct filesystem path
      :else
      (let [f (clojure.java.io/file resource-path)]
        (when (.exists f)
          (.getAbsolutePath f))))))

(defn ^{:stratum 0} image-env
  "The ENV of local image `image` as {name value} (`parse-inspected-env`),
   or nil on failure."
  [descriptor image]
  (try+
    (let [result (run-runtime descriptor "image" "inspect" image "--format" env-inspect-format)]
      (when (zero? (:exit result))
        (parse-inspected-env (:out result))))
    (catch Exception _ nil)))

(defn ^{:stratum 0} image-exists?
  "Check if a container image exists locally."
  [descriptor image]
  (let [result (run-runtime descriptor "image" "inspect" image)]
    (zero? (:exit result))))

(defn ^{:stratum 0} image-repo-digest
  "Return the repo-digest (sha256:…) string for a local image,
   or nil when the image is not found or the runtime is unavailable."
  [descriptor image]
  (try
    (let [result (run-runtime descriptor
                              "image" "inspect" image
                              "--format" "{{index .RepoDigests 0}}")]
      (when (zero? (:exit result))
        (some-> (:out result) clojure.string/trim not-empty)))
    (catch Exception _e
      nil)))

(defn ^{:stratum 0} image-repository
  "The repository image reference `image` names, without its tag or digest,
   in one spelling per repository. A colon before the last slash belongs to
   a registry port, as in `localhost:5000/x:tag`. The host is lower-cased
   in the root locale, and the path kept. Docker Hub is docker.io under any
   of its names (index.docker.io, registry-1.docker.io,
   registry.hub.docker.com), with or without port 443, and for a short
   name, and a one-part path there is under library/: `alpine`,
   `docker.io/alpine` and `index.docker.io:443/library/alpine:3` are all
   docker.io/library/alpine. It decides which repository a reference
   names, never whether it is pulled (`pullable-reference?`)."
  [image]
  (let [named (first (str/split (str image) #"@" 2))
        slash (str/last-index-of named "/")
        colon (str/last-index-of named ":")
        repo  (if (and colon (or (nil? slash) (> colon slash))) (subs named 0 colon) named)
        parts (str/split repo #"/")
        head  (.toLowerCase ^String (first parts) java.util.Locale/ROOT)
        host? (and (next parts)
                   (or (str/includes? head ".") (str/includes? head ":") (= "localhost" head)))
        host  (if host? head "docker.io")
        hub?  (contains? #{"docker.io" "index.docker.io" "registry-1.docker.io" "registry.hub.docker.com"}
                         (str/replace host #":443$" ""))
        path  (if host? (rest parts) parts)]
    (str/join "/" (concat [(if hub? "docker.io" host)]
                          (when (and hub? (= 1 (count path))) ["library"])
                          path))))

(defn ^{:stratum 0} image-tag
  "The tag that image reference `image` names, latest when it names none: the
   text after a colon after the last slash, before any digest. A colon
   before the last slash belongs to a registry port."
  [image]
  (let [named (first (str/split (str image) #"@" 2))
        slash (str/last-index-of named "/")
        colon (str/last-index-of named ":")]
    (if (and colon (or (nil? slash) (> colon slash))) (subs named (inc colon)) "latest")))

(defn ^{:stratum 0} image-id?
  "True when `image` is a local image id (`sha256:<64hex>`), as
   `ensure-task-image!` gives for a task image it built."
  [image]
  (boolean (re-matches #"sha256:[a-f0-9]{64}" (str image))))

(def ^{:stratum 0} ^:private qualified-name-pattern
  ;; host[:port]/path, as a regex source: the host has a dot or a port, or
  ;; is localhost; a port has no leading zero, so each port has one
  ;; spelling; each path component is lower-case, as the OCI distribution
  ;; spec requires. No transport prefix fits it.
  (str "(?:[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+(?::[1-9][0-9]{0,4})?|[A-Za-z0-9-]+:[1-9][0-9]{0,4}|localhost)"
       "/[a-z0-9]+(?:(?:[._]|__|-+)[a-z0-9]+)*(?:/[a-z0-9]+(?:(?:[._]|__|-+)[a-z0-9]+)*)*"))

(defn ^{:stratum 0} build-by-digest-refusal
  "err :image-ref-not-buildable for buildable images.edn entry `image` given
   by digest. A build names the image it makes by tag (`build -t`), so
   `ensure-task-image!` and `ensure-image!` refuse such an entry without
   running a build."
  [image]
  (result/err :image-ref-not-buildable
              (messages/t :oci/buildable-image-pinned {:image image})
              {:image image}))

(defn ^{:stratum 0} image-not-built
  "err :image-not-built for task image `catalog`, whose build from bundled
   Dockerfile `dockerfile` did not make an image, with `cause` the error
   that stopped it."
  [catalog dockerfile cause]
  (result/err :image-not-built
              (messages/t :oci/image-not-built {:image catalog})
              {:image catalog :dockerfile dockerfile :cause cause}))

(defn ^{:stratum 0} pull-image!
  "Pull `image` via the runtime. `resolve-image-digest!` calls it only for a
   plain, fully qualified digest reference outside the task images'
   repositories (`pullable-reference?`).
   Best-effort: a failed pull leaves the image absent, which the caller
   surfaces as a nil digest."
  [descriptor image]
  (try (run-runtime descriptor "pull" image) (catch Exception _ nil)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} task-image-key
  "The images.edn key of task image `image`, or nil when `image` is not a
   task image. A tag reference is an entry's image when it names the same
   repository (`image-repository`) and tag (`image-tag`) in any spelling:
   `miniforge/task-runner` is `docker.io/miniforge/task-runner:latest`. A
   digest reference matches an entry only as written. Task images are built
   here from their bundled Dockerfiles (`ensure-image!`) and never pulled."
  [image]
  (let [spelling (fn [ref] (if (str/includes? (str ref) "@") ref [(image-repository ref) (image-tag ref)]))]
    (some (fn [[k spec]] (when (= (spelling image) (spelling (:image spec))) k)) task-runner-images)))

(defn ^{:stratum 1} built-task-image
  "The id of the image this process built for `built-key`
   (`ensure-task-image!`), when that image is still present."
  [descriptor built-key]
  (when-let [built-id (get @built-task-images built-key)]
    (when (image-exists? descriptor built-id)
      built-id)))

(defn ^{:stratum 1} task-repository-image
  "The images.edn reference of the task image whose repository `image`
   names (`image-repository`), by any tag or digest, or nil. Task images are
   built here and never pulled, so no reference to their repositories is
   pulled either."
  [image]
  (let [repository (image-repository image)]
    (some #(when (= repository (image-repository %)) %) (map :image (vals task-runner-images)))))

(defn ^{:stratum 1} pullable-reference?
  "True when `image` may be pulled: a plain, fully qualified
   `host[:port]/path@sha256:<64 hex>` (`qualified-name-pattern`), with no
   transport prefix, no tag beside the digest and nothing after it. Every
   other reference is never pulled. `resolve-image-digest!` also refuses a
   task image's repository."
  [image]
  (boolean (re-matches (re-pattern (str qualified-name-pattern "@sha256:[a-f0-9]{64}")) (str image))))

(defn ^{:stratum 1} qualified-tag-reference?
  "True when `image` is a plain, fully qualified `host[:port]/path`, with an
   optional tag and no digest: the form an operator can pull by hand."
  [image]
  (boolean (re-matches (re-pattern (str qualified-name-pattern "(?::[A-Za-z0-9_][A-Za-z0-9_.-]{0,127})?"))
                       (str image))))

(defn ^{:stratum 1} container-image-digest
  "Return the SHA256 image digest for a container, or nil on failure."
  [descriptor container-name]
  (try
    (let [inspect-result (run-runtime descriptor
                                      "inspect" container-name
                                      "--format" "{{.Image}}")]
      (when (zero? (:exit inspect-result))
        (normalize-image-id (:out inspect-result))))
    (catch Exception _ nil)))

(defn ^{:stratum 1} image-config-digest
  "Return the bare `sha256:<64hex>` content-addressed config digest for a local
   image, or nil on failure. Uses the image `.Id` (always present on any local
   image, including ones built locally that carry no registry RepoDigests), so
   the pinned digest can be resolved BEFORE the container is created — the value
   the capsule security gate checks (runtime-require-image-digest-pin)."
  [descriptor image]
  (try
    (let [result (run-runtime descriptor
                              "image" "inspect" image
                              "--format" "{{.Id}}")]
      (when (zero? (:exit result))
        (normalize-image-id (:out result))))
    (catch Exception _ nil)))

(defn ^{:stratum 1} build-image!
  "Build a container image from a Dockerfile.

   Arguments:
   - descriptor: Runtime descriptor (use the same exe to build that runs)
   - image-name: Name:tag for the image
   - dockerfile-path: Resource path to Dockerfile

   Returns result monad with build info, :image-id the id of the image this
   build made (`--iidfile`), or error. A build that reports no id failed.
   The id is read only after the build succeeds: Docker Buildx removes the
   --iidfile before it builds, so a failed build can leave none. Since the
   runtime removes and recreates the file by name, it sits in a temp
   directory of its own, which only this user can enter, not in the shared
   temp directory."
  [descriptor image-name dockerfile-path]
  (if-let [abs-path (find-dockerfile-path dockerfile-path)]
    (let [context-dir (.getParent (clojure.java.io/file abs-path))
          iid-dir (Files/createTempDirectory "miniforge-image-id-" (make-array FileAttribute 0))
          ;; Made empty, as File/createTempFile did, so each runtime finds
          ;; the file it was given.
          iidfile (.toFile (Files/createFile (.resolve iid-dir "iid") (make-array FileAttribute 0)))
          [result image-id] (try
                              (let [result (run-runtime descriptor "build"
                                                        "--iidfile" (str iidfile)
                                                        "-t" image-name
                                                        "-f" abs-path
                                                        context-dir)]
                                [result (when (and (zero? (:exit result)) (.exists iidfile))
                                          (normalize-image-id (slurp iidfile)))])
                              (finally (.delete iidfile) (.delete (.toFile iid-dir))))]
      (if (and (zero? (:exit result)) image-id)
        (result/ok {:image image-name
                    :image-id image-id
                    :dockerfile dockerfile-path
                    :built? true})
        (result/err :build-failed {:image image-name
                                   :dockerfile dockerfile-path
                                   :error (:err result)})))
    (result/err :dockerfile-not-found {:path dockerfile-path})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} resolve-image-digest!
  "Resolve the pinned `sha256:<64hex>` digest of local image `image`: the
   production digest resolver injected into `security-gate-check`. Inspect
   does not pull, so a missing image is pulled first only when it is a
   plain, fully qualified digest reference (`pullable-reference?`) outside
   every task image's repository (`task-repository-image`). nil when the
   image is not local, which the security gate blocks."
  [descriptor image]
  (when (and (pullable-reference? image)
             (nil? (task-repository-image image))
             (not (image-exists? descriptor image)))
    (pull-image! descriptor image))
  (image-config-digest descriptor image))

(defn ^{:stratum 2} ensure-task-image!
  "The image to run for `image`, as ok {:image ref}. For a task image, ref is
   the id of a build from its bundled Dockerfile that this process made, even
   when an image is present under the name: that image may have been pulled.
   Each process builds a task image once for each runtime and build context
   (`context-sha256`), and again if the image it built is gone. The build
   runs from a copy of the context read when the key was hashed
   (`write-context!`), so the id is kept under the hash of what it was built
   from. A task image whose bundled Dockerfile is missing, so that there is
   no context to hash, is err :image-not-built with no build. One
   caller at a time checks for or builds it, and callers that overlap it
   take its result (`run-once-per-key!`). The capsule runs by that id, so
   neither a pulled image nor a re-tag of the name can take its place. A
   failed build is err :image-not-built, whose message says the image must
   be built locally; a task image given by digest is refused unbuilt
   (`build-by-digest-refusal`). ref is `image` itself when it is not a task
   image, which `resolve-image-digest!` resolves."
  [descriptor image]
  (let [image-key (task-image-key image)]
    (cond
      (nil? image-key)          (result/ok {:image image})
      (str/includes? image "@") (build-by-digest-refusal image)
      :else
      (let [{catalog :image dockerfile :dockerfile} (get task-runner-images image-key)
            context      (build-context dockerfile)
            context-hash (context-sha256 context)]
        (if (nil? context-hash)
          ;; No Dockerfile, so no context to key the build by: a build now
          ;; could read one that appeared since, and keep its id under a
          ;; key that names no content.
          (image-not-built catalog dockerfile {:code :dockerfile-not-found :data {:path dockerfile}})
          (let [built-key [descriptor image-key context-hash]]
            (run-once-per-key!
             task-image-builds built-key
             (fn []
               (if-let [built-id (built-task-image descriptor built-key)]
                 (result/ok {:image built-id})
                 (let [snapshot (write-context! context)]
                   (try
                     (-> (build-image! descriptor catalog snapshot)
                         (result/and-then (fn [{:keys [image-id]}]
                                            (swap! built-task-images assoc built-key image-id)
                                            (result/ok {:image image-id :built? true})))
                         ;; The cause names the copy's path; :dockerfile the bundled one.
                         (result/or-else (partial image-not-built catalog dockerfile)))
                     (finally (delete-context! snapshot)))))))))))))

(defn ^{:stratum 2} ensure-image!
  "Ensure a container image exists, building if necessary.

   Arguments:
   - descriptor: Runtime descriptor
   - image-key: Key from task-runner-images (:minimal or :clojure)
   - opts: {:force? bool} - force rebuild even if exists

   Returns result monad with image info. An entry given by digest is
   refused unbuilt (`build-by-digest-refusal`)."
  [descriptor image-key & {:keys [force?] :or {force? false}}]
  (if-let [image-spec (get task-runner-images image-key)]
    (let [{:keys [image dockerfile]} image-spec]
      (cond
        (str/includes? image "@") (build-by-digest-refusal image)
        (and (not force?) (image-exists? descriptor image))
        (result/ok {:image image
                    :dockerfile dockerfile
                    :built? false
                    :existed? true})
        :else (build-image! descriptor image dockerfile)))
    (result/err :unknown-image-key {:key image-key
                                    :available (keys task-runner-images)})))
