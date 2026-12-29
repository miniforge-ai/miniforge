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
   build. Task images are built here and never pulled."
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
   [slingshot.slingshot :refer [try+]]))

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
(def ^{:stratum 0} buildable-images
  "The images built here from bundled Dockerfiles and never pulled: the task
   runners and the images marked :sidecar? (`images/buildable-images`).
   Sourced from `runtime/images.edn` so image references stay
   configuration-not-code.
   Resolved at namespace load and exposed as a map for callers that expect
   map semantics."
  (images/buildable-images))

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

(def ^{:stratum 0} ^:private qualified-name-pattern
  ;; host[:port]/path, as a regex source: the host has a dot or a port, or
  ;; is localhost; a port has no leading zero, so each port has one
  ;; spelling; each path component is lower-case, as the OCI distribution
  ;; spec requires. No transport prefix fits it.
  (str "(?:[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+(?::[1-9][0-9]{0,4})?|[A-Za-z0-9-]+:[1-9][0-9]{0,4}|localhost)"
       "/[a-z0-9]+(?:(?:[._]|__|-+)[a-z0-9]+)*(?:/[a-z0-9]+(?:(?:[._]|__|-+)[a-z0-9]+)*)*"))

(def ^{:stratum 0} identity-inspect-format
  "`inspect --format` template printing the image's id and, on the next
   line, its `ai.miniforge.sidecar` label, empty without one. An image
   marked :sidecar? in images.edn sets that label in its Dockerfile
   (Dockerfile.git-helper).
   It names the Go fields of the inspect result: `.ID`, not the JSON key
   `.Id`. The Docker CLI runs the template on that result first and, when
   that fails, on the inspect JSON with missing keys as errors, where an
   image without labels has no `Labels` key, so the inspect would fail.
   Podman accepts both. An image with no config or no labels prints an
   empty label line (`with`)."
  "{{.ID}}{{println}}{{with .Config}}{{with .Labels}}{{index . \"ai.miniforge.sidecar\"}}{{end}}{{end}}")

(defn ^{:stratum 0} sidecar-image-refusal
  "The :sidecar-image failure for IMAGE, a sidecar's image named as a
   task's: a sidecar runs next to a capsule and never holds a task."
  [image]
  (result/err :sidecar-image (messages/t :oci/sidecar-image-refused {:image image}) {:image image}))

(defn ^{:stratum 0} build-by-digest-refusal
  "err :image-ref-not-buildable for buildable images.edn entry `image` given
   by digest. A build names the image it makes by tag (`build -t`), so
   `ensure-task-image!` and `ensure-image!` refuse such an entry without
   running a build."
  [image]
  (result/err :image-ref-not-buildable
              (messages/t :oci/buildable-image-pinned {:image image})
              {:image image}))

(defn ^{:stratum 0} pull-image!
  "Pull `image` via the runtime. `resolve-image!` calls it only for a
   plain, fully qualified digest reference outside the task images'
   repositories (`pullable-reference?`).
   Best-effort: a failed pull leaves the image absent, which the caller
   surfaces as a nil digest."
  [descriptor image]
  (try (run-runtime descriptor "pull" image) (catch Exception _ nil)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} task-image-key
  "The images.edn key of `image`, a task image or one marked :sidecar?,
   both built here (`buildable-images`), or nil when it is neither. Those images are built
   from their bundled Dockerfiles (`ensure-image!`) and never pulled."
  [image]
  (some (fn [[k spec]] (when (= image (:image spec)) k)) buildable-images))

(defn ^{:stratum 1} task-repository-image
  "The images.edn reference of the image built here (`buildable-images`)
   whose repository `image` names (`image-repository`), by any tag or
   digest, or nil. Those images are never pulled, so no reference to their
   repositories is pulled either."
  [image]
  (let [repository (image-repository image)]
    (some #(when (= repository (image-repository %)) %) (map :image (vals buildable-images)))))

(defn ^{:stratum 1} sidecar-repository-image
  "The images.edn reference of the sidecar (an entry marked :sidecar?)
   whose repository `image` names (`image-repository`), by any tag or
   digest, or nil. A sidecar runs next to a capsule and never holds a
   task."
  [image]
  (let [repository (image-repository image)]
    (some (fn [[_ e]] (when (and (:sidecar? e) (= repository (image-repository (:image e)))) (:image e)))
          buildable-images)))

(defn ^{:stratum 1} pullable-reference?
  "True when `image` may be pulled: a plain, fully qualified
   `host[:port]/path@sha256:<64 hex>` (`qualified-name-pattern`), with no
   transport prefix, no tag beside the digest and nothing after it. Every
   other reference is never pulled. `resolve-image!` also refuses a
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

(defn ^{:stratum 1} image-identity
  "{:digest :sidecar} of local image `image`, from one inspect
   (`identity-inspect-format`), or nil on failure. :digest is the bare
   `sha256:<64hex>` content-addressed config digest, from the image `.Id`
   (always present on any local image, including ones built locally that
   carry no registry RepoDigests), so the pinned digest can be resolved
   BEFORE the container is created — the value the capsule security gate
   checks (runtime-require-image-digest-pin). :sidecar is the value of the
   image's `ai.miniforge.sidecar` label, or nil without one: all the
   inspect printed after the id's line break, but for the one line break
   the CLI ends its output with, untrimmed, so a value that holds a line
   break or blanks is read whole."
  [descriptor image]
  (try
    (let [result     (run-runtime descriptor "image" "inspect" image "--format" identity-inspect-format)
          out        (str (:out result))
          [id label] (str/split (cond-> out (str/ends-with? out "\n") (subs 0 (dec (count out)))) #"\n" 2)
          digest     (normalize-image-id id)]
      (when (and (zero? (:exit result)) digest)
        {:digest digest :sidecar (not-empty label)}))
    (catch Exception _ nil)))

(defn ^{:stratum 1} build-image!
  "Build a container image from a Dockerfile.

   Arguments:
   - descriptor: Runtime descriptor (use the same exe to build that runs)
   - image-name: Name:tag for the image
   - dockerfile-path: Resource path to Dockerfile

   Returns result monad with build info or error: :build-failed, whose
   data holds the image, the Dockerfile and the runtime's stderr, or
   :dockerfile-not-found, whose data holds the path, each with a catalog
   message."
  [descriptor image-name dockerfile-path]
  (if-let [abs-path (find-dockerfile-path dockerfile-path)]
    (let [context-dir (.getParent (clojure.java.io/file abs-path))
          _dockerfile-name (.getName (clojure.java.io/file abs-path))
          result (run-runtime descriptor "build"
                              "-t" image-name
                              "-f" abs-path
                              context-dir)]
      (if (zero? (:exit result))
        (result/ok {:image image-name
                    :dockerfile dockerfile-path
                    :built? true})
        (result/err :build-failed
                    (messages/t :oci/image-build-failed {:image image-name :dockerfile dockerfile-path})
                    {:image image-name :dockerfile dockerfile-path :error (:err result)})))
    (result/err :dockerfile-not-found
                (messages/t :oci/dockerfile-not-found {:path dockerfile-path})
                {:path dockerfile-path})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} resolve-image!
  "`image-identity` of local image `image`: its pinned `sha256:<64hex>`
   digest, which the acquire gives `security-gate-check`, and its sidecar
   label. Inspect does not pull, so a missing image is pulled first only
   when it is a plain, fully qualified digest reference
   (`pullable-reference?`) outside every task image's repository
   (`task-repository-image`). nil when the image is not local, which the
   security gate blocks."
  [descriptor image]
  (when (and (pullable-reference? image)
             (nil? (task-repository-image image))
             (not (image-exists? descriptor image)))
    (pull-image! descriptor image))
  (image-identity descriptor image))

(defn ^{:stratum 2} ensure-task-image!
  "Build task image `image` from its bundled Dockerfile when it is not
   present locally. A task image is never pulled, so a build that fails is
   err :image-not-built, whose message says the image must be built
   locally. A task image given by digest is refused unbuilt
   (`build-by-digest-refusal`). An image marked :sidecar?, by any tag or
   digest (`sidecar-repository-image`), is refused, built or not: it never holds a
   task. ok when the image is present, or when it is not a task image,
   which `resolve-image!` resolves."
  [descriptor image]
  (let [image-key (task-image-key image)]
    (cond
      (sidecar-repository-image image) (sidecar-image-refusal image)

      (nil? image-key)                 (result/ok {:image image})
      (str/includes? image "@")        (build-by-digest-refusal image)
      (image-exists? descriptor image) (result/ok {:image image :existed? true})
      :else
      (result/or-else (build-image! descriptor image (get-in buildable-images [image-key :dockerfile]))
                      (fn [error]
                        (result/err :image-not-built
                                    (messages/t :oci/image-not-built {:image image})
                                    {:image image :cause error}))))))

(defn ^{:stratum 2} ensure-image!
  "Ensure a container image exists, building if necessary.

   Arguments:
   - descriptor: Runtime descriptor
   - image-key: Key from buildable-images (:minimal, :clojure or one marked :sidecar?)
   - opts: {:force? bool} - force rebuild even if exists

   Returns result monad with image info. An entry given by digest is
   refused unbuilt (`build-by-digest-refusal`). No build starts while
   this thread has an interrupt pending: an inspect that an interrupt
   ended reads as a missing image, so then the result is :interrupted."
  [descriptor image-key & {:keys [force?] :or {force? false}}]
  (if-let [image-spec (get buildable-images image-key)]
    (let [{:keys [image dockerfile]} image-spec]
      (cond
        (str/includes? image "@") (build-by-digest-refusal image)
        (and (not force?) (image-exists? descriptor image))
        (result/ok {:image image
                    :dockerfile dockerfile
                    :built? false
                    :existed? true})
        (.isInterrupted (Thread/currentThread))
        (result/err :interrupted (messages/t :oci/image-build-interrupted {:image image}) {:image image})
        :else (build-image! descriptor image dockerfile)))
    (result/err :unknown-image-key
                (messages/t :oci/unknown-image-key {:key image-key :available (vec (sort (keys buildable-images)))})
                {:key image-key :available (keys buildable-images)})))
