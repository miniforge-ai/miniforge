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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli-image-test
  "OCI-CLI task-runner image functions with the runtime CLI stubbed: digest
   reads, pulls, the Dockerfile lookup and build, and ensure. Task images
   are never pulled; each process builds the task images it runs, and runs
   them by the id it built."
  (:require
   [ai.miniforge.dag-executor.protocols.executor :as proto]
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.images :as images]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli :as oci-cli]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.capsule-git :as cap-git]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.container :as oci-ctr]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.image :as oci-img]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :as oci-run]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private digest
  (str "sha256:" (apply str (repeat 64 "a"))))

(defn- ^{:stratum 0} docker []
  (descriptor/make-descriptor {:runtime-kind :docker}))

(defn- ^{:stratum 0} jar-with-resource
  "A temp JAR holding `path` with `content`, as a URL a class loader reads."
  [path content]
  (let [jar (java.io.File/createTempFile "miniforge-test-" ".jar")]
    (.deleteOnExit jar)
    (with-open [out (java.util.jar.JarOutputStream. (io/output-stream jar))]
      (.putNextEntry out (java.util.jar.JarEntry. ^String path))
      (.write out (.getBytes ^String content "UTF-8"))
      (.closeEntry out))
    (.toURL (.toURI jar))))

(defn- ^{:stratum 0} runtime-stub
  "A stand-in for `run-runtime` over one local image store. `present` is an
   atom of the image references present and `calls` an atom of each argv.
   Inspect of a present image prints `id`, or the reference itself when it
   is an image id; a pull makes its image present; a build, when
   `build-ok?`, writes the id `sha256:bb…` to its --iidfile and makes the
   image and that id present, and fails otherwise. Tests read that id from
   what they build."
  [present calls id build-ok?]
  (fn [_d & args]
    (let [args (vec args)]
      (swap! calls conj args)
      (case (first args)
        "image" (let [ref (nth args 2)]
                  {:exit (if (contains? @present ref) 0 1)
                   :out  (str (if (str/starts-with? ref "sha256:") ref id) "\n")})
        "pull"  (do (swap! present conj (second args)) {:exit 0 :out ""})
        "build" (if build-ok?
                  (let [built (str "sha256:" (apply str (repeat 64 "b")))]
                    (spit (nth args 2) built)
                    (swap! present conj (nth args 4) built)
                    {:exit 0 :out ""})
                  {:exit 1 :out "" :err "build failed"})
        {:exit 0 :out ""}))))

(defn- ^{:stratum 0} builds
  "The images built among `calls`."
  [calls]
  (keep #(when (= "build" (first %)) (nth % 4)) calls))

(defn- ^{:stratum 0} pulls
  "The pull argvs among `calls`."
  [calls]
  (filterv #(= "pull" (first %)) calls))

(defn- ^{:stratum 0} start-waiting!
  "Run `f` on a new thread, delivering its value to the promise returned,
   once the thread waits (on another caller's run) or within 5 s."
  [f]
  (let [value  (promise)
        thread (Thread. ^Runnable (fn [] (deliver value (f))))
        until  (+ (System/currentTimeMillis) 5000)]
    (.start thread)
    (while (and (not= Thread$State/WAITING (.getState thread)) (< (System/currentTimeMillis) until))
      (Thread/sleep 1))
    value))

(deftest ^{:stratum 0} buildable-catalog-entries-are-tagged-test
  (testing "every images.edn entry with a :dockerfile names its image by tag,
            since a build names the image it makes by tag"
    (doseq [[k {:keys [image dockerfile]}] @images/images
            :when dockerfile]
      (is (not (str/includes? image "@")) k)
      (is (re-find #":[^/:]+$" image) k))))

(deftest ^{:stratum 0} test-the-context-hash-follows-every-file-of-the-context
  (testing "given a change to any file of the Dockerfile's directory → another
            hash; given a missing Dockerfile → no context and no hash"
    (let [dir (.toFile (java.nio.file.Files/createTempDirectory "miniforge-ctx-" (make-array java.nio.file.attribute.FileAttribute 0)))
          df  (io/file dir "Dockerfile.t")
          sib (io/file dir "other")]
      (spit df "FROM scratch\n")
      (spit sib "one")
      (let [hash   #(oci-img/context-sha256 (oci-img/build-context (.getAbsolutePath df)))
            before (hash)]
        (is (re-matches #"[a-f0-9]{64}" before))
        (is (= before (hash)))
        (spit sib "two")
        (is (not= before (hash))))
      (run! #(.delete ^java.io.File %) [df sib dir]))
    (is (nil? (oci-img/build-context "no/such/Dockerfile")))
    (is (nil? (oci-img/context-sha256 nil)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} image-repo-digest-test
  (testing "the first RepoDigest, trimmed; nil when inspect fails, prints
            nothing, or throws"
    (with-redefs [oci-run/run-runtime (fn [_d & args]
                                        (is (= ["image" "inspect" "img" "--format" "{{index .RepoDigests 0}}"] args))
                                        {:exit 0 :out "repo@sha256:abc\n"})]
      (is (= "repo@sha256:abc" (oci-img/image-repo-digest (docker) "img"))))
    (with-redefs [oci-run/run-runtime (fn [& _] {:exit 0 :out "\n"})]
      (is (nil? (oci-img/image-repo-digest (docker) "img"))))
    (with-redefs [oci-run/run-runtime (fn [& _] {:exit 1 :out "" :err "no such image"})]
      (is (nil? (oci-img/image-repo-digest (docker) "img"))))
    (with-redefs [oci-run/run-runtime (fn [& _] (throw (ex-info "no runtime" {})))]
      (is (nil? (oci-img/image-repo-digest (docker) "img"))))))

(deftest ^{:stratum 1} pull-image-is-best-effort-test
  (testing "a pull that throws (no runtime) is nil, not an exception"
    (with-redefs [oci-run/run-runtime (fn [& _] (throw (ex-info "no runtime" {})))]
      (is (nil? (oci-img/pull-image! (docker) "img"))))))

(deftest ^{:stratum 1} resolve-image-digest-never-pulls-a-task-image-test
  (testing "no task image missing locally is pulled, so none resolves a digest"
    (doseq [[_ {:keys [image]}] oci-img/task-runner-images]
      (let [calls (atom [])]
        (with-redefs [oci-run/run-runtime (runtime-stub (atom #{}) calls digest true)]
          (is (nil? (oci-img/resolve-image-digest! (docker) image)) image)
          (is (= [] (pulls @calls)) image))))))

(deftest ^{:stratum 1} resolve-image-digest-never-pulls-a-pinned-task-image-test
  (testing "a task image is never pulled, even when images.edn pins it by digest"
    (let [pinned (str "docker.io/example/task@" digest)
          calls  (atom [])]
      (with-redefs [oci-img/task-runner-images {:pinned {:image pinned :dockerfile "Dockerfile.t"}}
                    oci-run/run-runtime        (runtime-stub (atom #{}) calls digest true)]
        (is (nil? (oci-img/resolve-image-digest! (docker) pinned)))
        (is (= [] (pulls @calls)))))))

(deftest ^{:stratum 1} resolve-image-digest-never-pulls-a-digest-of-a-task-repository-test
  (testing "a digest reference to a task image's repository is never pulled,
            though the catalog lists that repository by tag, under any of
            Docker Hub's host names"
    (doseq [[_ {:keys [image]}] oci-img/task-runner-images
            host                ["docker.io" "index.docker.io" "registry-1.docker.io"
                                 "registry.hub.docker.com" "Docker.IO" "registry-1.docker.io:443"
                                 "docker.io:443"]]
      (let [path   (subs (oci-img/image-repository image) (count "docker.io/"))
            pinned (str host "/" path "@" digest)
            calls  (atom [])]
        (is (= image (oci-img/task-repository-image pinned)) pinned)
        (with-redefs [oci-run/run-runtime (runtime-stub (atom #{}) calls digest true)]
          (is (nil? (oci-img/resolve-image-digest! (docker) pinned)) pinned)
          (is (= [] (pulls @calls)) pinned))))))

(deftest ^{:stratum 1} resolve-image-digest-never-pulls-a-zero-padded-port-test
  (testing "a port with a leading zero, which a client reads as the same
            port, is outside the allowlist, so it is never pulled, whether
            the repository is a task image's or not"
    (doseq [[_ {:keys [image]}] oci-img/task-runner-images
            host                ["docker.io:0443" "registry-1.docker.io:00443"]]
      (let [path   (subs (oci-img/image-repository image) (count "docker.io/"))
            pinned (str host "/" path "@" digest)
            calls  (atom [])]
        (is (not (oci-img/pullable-reference? pinned)) pinned)
        (with-redefs [oci-run/run-runtime (runtime-stub (atom #{}) calls digest true)]
          (is (nil? (oci-img/resolve-image-digest! (docker) pinned)) pinned)
          (is (= [] (pulls @calls)) pinned))))
    (let [calls  (atom [])
          pinned (str "ghcr.io:0443/example/tool@" digest)]
      (with-redefs [oci-run/run-runtime (runtime-stub (atom #{}) calls digest true)]
        (is (nil? (oci-img/resolve-image-digest! (docker) pinned)))
        (is (= [] (pulls @calls)))))))

(deftest ^{:stratum 1} resolve-image-digest-pulls-only-a-plain-qualified-digest-test
  (testing "only a plain, fully qualified host/path@sha256 reference outside
            the task repositories is pulled when missing; a transport prefix,
            a short name, a tag beside the digest or anything after it is
            never pulled"
    (doseq [[image pulled?] [[(str "ghcr.io/example/tool@" digest)               true]
                             [(str "localhost:5000/example/tool@" digest)        true]
                             [(str "docker://docker.io/library/alpine@" digest)  false]
                             [(str "containers-storage:docker.io/library/alpine@" digest) false]
                             [(str "alpine@" digest)                             false]
                             [(str "library/alpine@" digest)                     false]
                             [(str "docker.io/library/alpine:3@" digest)         false]
                             [(str "docker.io/library/alpine@" digest ":x")      false]
                             [(str "docker.io/Library/alpine@" digest)           false]]]
      (let [calls (atom [])]
        (with-redefs [oci-run/run-runtime (runtime-stub (atom #{}) calls digest true)]
          (oci-img/resolve-image-digest! (docker) image)
          (is (= (if pulled? [["pull" image]] []) (pulls @calls)) image))))))

(deftest ^{:stratum 1} task-repository-under-a-turkish-locale-is-never-pulled-test
  (testing "the host folds in the root locale, so Docker.IO is docker.io under
            a Turkish default locale, where I lower-cases to a dotless i"
    (let [default (java.util.Locale/getDefault)
          [_ {:keys [image]}] (first oci-img/task-runner-images)
          pinned  (str "Docker.IO/" (subs (oci-img/image-repository image) (count "docker.io/")) "@" digest)
          calls   (atom [])]
      (try
        (java.util.Locale/setDefault (java.util.Locale/forLanguageTag "tr-TR"))
        (is (= image (oci-img/task-repository-image pinned)))
        (with-redefs [oci-run/run-runtime (runtime-stub (atom #{}) calls digest true)]
          (is (nil? (oci-img/resolve-image-digest! (docker) pinned)))
          (is (= [] (pulls @calls))))
        (finally
          (java.util.Locale/setDefault default))))))

(deftest ^{:stratum 1} image-repository-test
  (testing "the repository drops the tag or digest, keeps a registry port and
            fills in the registry a short name means"
    (doseq [[image repository] [["docker.io/miniforge/task-runner:latest"  "docker.io/miniforge/task-runner"]
                                [(str "docker.io/miniforge/task-runner@" digest) "docker.io/miniforge/task-runner"]
                                ["docker.io/miniforge/task-runner:1@sha256:abc" "docker.io/miniforge/task-runner"]
                                ["localhost:5000/x:tag"                    "localhost:5000/x"]
                                ["localhost:5000/x"                        "localhost:5000/x"]
                                ["localhost/x:tag"                         "localhost/x"]
                                ["miniforge/task-runner:latest"            "docker.io/miniforge/task-runner"]
                                ["alpine"                                  "docker.io/library/alpine"]
                                ["ghcr.io/a/b/c:1"                         "ghcr.io/a/b/c"]
                                ["GHCR.io/A/b:1"                           "ghcr.io/A/b"]
                                ["docker.io/alpine"                        "docker.io/library/alpine"]
                                ["index.docker.io/library/alpine:3"        "docker.io/library/alpine"]
                                ["registry.hub.docker.com/alpine"          "docker.io/library/alpine"]
                                ["Registry-1.Docker.IO/a/b"                "docker.io/a/b"]
                                ["registry-1.docker.io:443/a/b"            "docker.io/a/b"]
                                ["ghcr.io:443/a/b"                         "ghcr.io:443/a/b"]]]
      (is (= repository (oci-img/image-repository image)) image)))
  (testing "a reference to a task image's repository, by any tag or digest,
            gives that task image's catalog reference; any other gives nil"
    (doseq [[_ {:keys [image]}] oci-img/task-runner-images]
      (let [repository (oci-img/image-repository image)]
        (is (= image (oci-img/task-repository-image image)))
        (is (= image (oci-img/task-repository-image (str repository ":other"))))
        (is (= image (oci-img/task-repository-image (str repository "@" digest))))
        (is (nil? (oci-img/task-repository-image (str repository "-other:latest"))))))
    (is (nil? (oci-img/task-repository-image "docker.io/library/alpine:latest")))))

(deftest ^{:stratum 1} resolve-image-digest-pulls-only-a-missing-pinned-image-test
  (testing "a local image is not pulled; a missing digest-pinned image is
            pulled before its config digest is read; a missing tag reference
            is not pulled"
    (let [pinned (str "docker.io/library/alpine@" digest)
          tagged "docker.io/library/alpine:latest"]
      (doseq [[image present resolved pulled] [[pinned #{pinned} digest []]
                                               [pinned #{}       digest [["pull" pinned]]]
                                               [tagged #{tagged} digest []]
                                               [tagged #{}       nil    []]]]
        (let [calls (atom [])]
          (with-redefs [oci-run/run-runtime (runtime-stub (atom present) calls digest true)]
            (is (= resolved (oci-img/resolve-image-digest! (docker) image)) image)
            (is (= pulled (pulls @calls)) image)))))))

(deftest ^{:stratum 1} pullable-and-qualified-tag-reference-test
  (testing "a pullable reference is a plain, fully qualified digest reference;
            a qualified tag reference is the same name with an optional tag
            and no digest"
    (is (oci-img/pullable-reference? (str "docker.io/library/alpine@" digest)))
    (is (oci-img/pullable-reference? (str "Registry-1.Docker.IO:443/a/b@" digest)))
    (is (not (oci-img/pullable-reference? "docker.io/library/alpine:latest")))
    (is (not (oci-img/pullable-reference? "docker.io/library/alpine@sha256:abc")))
    (is (not (oci-img/pullable-reference? (str "oci:docker.io/a@" digest))))
    (is (not (oci-img/pullable-reference? nil)))
    (is (oci-img/qualified-tag-reference? "docker.io/library/alpine:3.25"))
    (is (oci-img/qualified-tag-reference? "localhost:5000/x"))
    (is (not (oci-img/qualified-tag-reference? "localhost:05000/x")))
    (is (not (oci-img/pullable-reference? (str "ghcr.io:0443/a/b@" digest))))
    (is (not (oci-img/qualified-tag-reference? "alpine:3.25")))
    (is (not (oci-img/qualified-tag-reference? "docker://docker.io/library/alpine:3.25")))
    (is (not (oci-img/qualified-tag-reference? (str "docker.io/library/alpine@" digest))))))

(deftest ^{:stratum 1} find-dockerfile-path-gives-a-jar-dockerfile-its-own-directory-test
  (testing "a Dockerfile read from a JAR is extracted into a directory holding
            nothing else, since build-image! sends that directory as the build
            context; a filesystem path is returned as it is; a missing one is nil"
    (let [loader (java.net.URLClassLoader. (into-array java.net.URL [(jar-with-resource "dk/Dockerfile.t" "FROM scratch\n")])
                                           (.getContextClassLoader (Thread/currentThread)))
          thread (Thread/currentThread)
          before (.getContextClassLoader thread)
          path   (try
                   (.setContextClassLoader thread loader)
                   (oci-img/find-dockerfile-path "dk/Dockerfile.t")
                   (finally (.setContextClassLoader thread before)))
          dir    (.getParentFile (io/file path))]
      (is (= "FROM scratch\n" (slurp path)))
      (is (= ["Dockerfile"] (vec (.list dir))))
      (is (not= (.getCanonicalPath (io/file (System/getProperty "java.io.tmpdir")))
                (.getCanonicalPath dir)))))
  (let [f (java.io.File/createTempFile "Dockerfile" ".t")]
    (.deleteOnExit f)
    (is (= (.getAbsolutePath f) (oci-img/find-dockerfile-path (.getAbsolutePath f)))))
  (is (nil? (oci-img/find-dockerfile-path "no/such/Dockerfile"))))

(deftest ^{:stratum 1} build-image-builds-from-the-dockerfile-directory-test
  (testing "given a build that writes its --iidfile → build-image! tags the
            image, names the Dockerfile, sends its directory as the context
            and returns the id; given a failed build, a build that reports no
            id or a missing Dockerfile → an error"
    (let [f    (java.io.File/createTempFile "Dockerfile" ".t")
          args (atom nil)
          dir-perms (atom nil)
          iid  (str "sha256:" (apply str (repeat 64 "c")))]
      (.deleteOnExit f)
      (with-redefs [oci-run/run-runtime (fn [_d & a]
                                          (reset! args (vec a))
                                          (reset! dir-perms (java.nio.file.attribute.PosixFilePermissions/toString
                                                             (java.nio.file.Files/getPosixFilePermissions
                                                              (.toPath (.getParentFile (io/file (nth a 2))))
                                                              (make-array java.nio.file.LinkOption 0))))
                                          (spit (nth a 2) iid)
                                          {:exit 0 :out ""})]
        (is (= {:image "img:1" :image-id iid :dockerfile (.getAbsolutePath f) :built? true}
               (:data (oci-img/build-image! (docker) "img:1" (.getAbsolutePath f)))))
        (is (= ["build" "--iidfile"] (take 2 @args)))
        (is (= ["-t" "img:1" "-f" (.getAbsolutePath f) (.getParent f)] (drop 3 @args)))
        (is (not (.exists (io/file (nth @args 2)))) "the iidfile is removed")
        (is (= "rwx------" @dir-perms) "the iidfile's directory is this user's alone")
        (is (not= (.getCanonicalPath (io/file (System/getProperty "java.io.tmpdir")))
                  (.getCanonicalPath (.getParentFile (io/file (nth @args 2)))))
            "not the shared temp directory")
        (is (not (.exists (.getParentFile (io/file (nth @args 2))))) "and is removed too"))
      (with-redefs [oci-run/run-runtime (fn [& _] {:exit 0 :out ""})]
        (is (= :build-failed (:code (:error (oci-img/build-image! (docker) "img:1" (.getAbsolutePath f)))))))
      (with-redefs [oci-run/run-runtime (fn [& _] {:exit 1 :out "" :err "bad"})]
        (is (= :build-failed (:code (:error (oci-img/build-image! (docker) "img:1" (.getAbsolutePath f))))))))
    (is (= :dockerfile-not-found
           (:code (:error (oci-img/build-image! (docker) "img:1" "no/such/Dockerfile")))))))

(deftest ^{:stratum 1} buildable-entry-given-by-digest-is-refused-unbuilt-test
  (testing "ensure-task-image! and ensure-image! refuse a buildable entry given
            by digest with :image-ref-not-buildable, without a build or pull"
    (let [pinned (str "docker.io/example/task@" digest)
          calls  (atom [])]
      (with-redefs [oci-img/task-runner-images {:pinned {:image pinned :dockerfile "Dockerfile.t"}}
                    oci-run/run-runtime        (runtime-stub (atom #{}) calls digest true)]
        (doseq [r [(oci-img/ensure-task-image! (docker) pinned)
                   (oci-img/ensure-image! (docker) :pinned)
                   (oci-img/ensure-image! (docker) :pinned :force? true)]]
          (is (= :image-ref-not-buildable (:code (:error r))))
          (is (= (messages/t :oci/buildable-image-pinned {:image pinned}) (:message (:error r)))))
        (is (= [] @calls))))))

(deftest ^{:stratum 1} ensure-image-test
  (testing "an existing image is not rebuilt unless forced; an unknown key is an error"
    (let [[k {:keys [image]}] (first oci-img/task-runner-images)
          built (atom [])]
      (with-redefs [oci-img/image-exists? (fn [_ _] true)
                    oci-img/build-image!  (fn [_ img df] (swap! built conj [img df]) (result/ok {:built? true}))]
        (is (= {:image image :dockerfile (:dockerfile (get oci-img/task-runner-images k))
                :built? false :existed? true}
               (:data (oci-img/ensure-image! (docker) k))))
        (is (empty? @built))
        (is (:built? (:data (oci-img/ensure-image! (docker) k :force? true))))
        (is (= [image] (map first @built))))
      (is (= :unknown-image-key (:code (:error (oci-img/ensure-image! (docker) :no-such-key))))))))

(deftest ^{:stratum 1} test-a-task-image-is-built-once-per-process-and-never-pulled
  (testing "given a task image present under its name → built once per process,
            its ref the built id, a second ensure reusing that id, nothing
            pulled; given an image that is not a task image → left to
            resolve-image-digest!"
    (let [[_ {:keys [image]}] (first oci-img/task-runner-images)]
      (doseq [present [#{} #{image}]]
        (let [calls (atom [])]
          (with-redefs [oci-img/built-task-images (atom {})
                        oci-run/run-runtime       (runtime-stub (atom present) calls digest true)]
            (let [built (:data (oci-img/ensure-task-image! (docker) image))]
              (is (:built? built))
              (is (oci-img/image-id? (:image built)))
              (is (not= digest (:image built)) "not the id of the image present under the name")
              (is (= {:image (:image built)} (:data (oci-img/ensure-task-image! (docker) image)))))
            (is (= [image] (builds @calls)) (pr-str present))
            (is (= [] (pulls @calls)))))))
    (let [calls (atom [])]
      (with-redefs [oci-img/built-task-images (atom {})
                    oci-run/run-runtime       (runtime-stub (atom #{}) calls digest true)]
        (is (= {:image "docker.io/library/alpine:latest"}
               (:data (oci-img/ensure-task-image! (docker) "docker.io/library/alpine:latest"))))
        (is (= [] (builds @calls)))))))

(deftest ^{:stratum 1} test-a-task-image-is-built-again-when-its-key-or-image-changes
  (testing "given another build context, another runtime, or a built image
            that is gone → built again"
    (let [[_ {:keys [image]}] (first oci-img/task-runner-images)
          podman (descriptor/make-descriptor {:runtime-kind :podman})]
      (let [calls    (atom [])
            contexts (atom ["context-a" "context-b"])]
        (with-redefs [oci-img/built-task-images    (atom {})
                      oci-img/context-sha256       (fn [_] (ffirst (swap-vals! contexts rest)))
                      oci-run/run-runtime          (runtime-stub (atom #{}) calls digest true)]
          (oci-img/ensure-task-image! (docker) image)
          (oci-img/ensure-task-image! (docker) image)
          (is (= [image image] (builds @calls)))))
      (let [calls (atom [])]
        (with-redefs [oci-img/built-task-images (atom {})
                      oci-run/run-runtime       (runtime-stub (atom #{}) calls digest true)]
          (oci-img/ensure-task-image! (docker) image)
          (oci-img/ensure-task-image! podman image)
          (is (= [image image] (builds @calls)))))
      (let [calls   (atom [])
            present (atom #{})]
        (with-redefs [oci-img/built-task-images (atom {})
                      oci-run/run-runtime       (runtime-stub present calls digest true)]
          (let [built (:image (:data (oci-img/ensure-task-image! (docker) image)))]
            (swap! present disj built)
            (is (= {:image built :built? true} (:data (oci-img/ensure-task-image! (docker) image)))))
          (is (= [image image] (builds @calls))))))))

(deftest ^{:stratum 1} ensure-task-image-failed-build-is-image-not-built-test
  (testing "a task image whose build fails is err :image-not-built, whose
            message names the image and says it must be built locally; it is
            not pulled"
    (let [[_ {:keys [image]}] (first oci-img/task-runner-images)
          calls (atom [])]
      (with-redefs [oci-img/built-task-images (atom {})
                    oci-run/run-runtime       (runtime-stub (atom #{}) calls digest false)]
        (let [r       (oci-img/ensure-task-image! (docker) image)
              message (get-in r [:error :message])]
          (is (= :image-not-built (get-in r [:error :code])))
          (is (= (messages/t :oci/image-not-built {:image image}) message))
          (is (str/includes? message image))
          (is (str/includes? message "ensure-image!"))
          (is (str/includes? message "never pulled"))
          (is (= :build-failed (get-in r [:error :data :cause :code])))
          (is (= [] (pulls @calls))))))))

(deftest ^{:stratum 1} test-a-task-image-is-built-from-the-context-its-key-was-hashed-from
  (testing "given a bundled Dockerfile that changes after its key was hashed →
            the build runs from a copy of the context read for the key, the
            copy is removed after it, and the context's next version builds
            again"
    (let [dir   (.toFile (java.nio.file.Files/createTempDirectory "miniforge-ctx-" (make-array java.nio.file.attribute.FileAttribute 0)))
          live  (io/file dir "Dockerfile.t")
          image "docker.io/example/task:latest"
          sent  (atom [])
          stub  (runtime-stub (atom #{}) (atom []) digest true)
          real-run-once oci-img/run-once-per-key!]
      (spit live "FROM a\n")
      (with-redefs [oci-img/task-runner-images {:t {:image image :dockerfile (.getAbsolutePath live)}}
                    oci-img/built-task-images  (atom {})
                    oci-img/run-once-per-key!  (fn [in-flight k f]
                                                 ;; The bundled file changes after the key was hashed.
                                                 (spit live "FROM b\n")
                                                 (real-run-once in-flight k f))
                    oci-run/run-runtime        (fn [d & args]
                                                 (when (= "build" (first args))
                                                   (swap! sent conj [(slurp (nth args 6)) (nth args 7)]))
                                                 (apply stub d args))]
        (oci-img/ensure-task-image! (docker) image)
        (oci-img/ensure-task-image! (docker) image))
      (is (= ["FROM a\n" "FROM b\n"] (map first @sent)) "the first build sent A, the context its key was hashed from")
      (is (not-any? #(.exists (io/file (second %))) @sent) "each copy is removed")
      (run! #(.delete ^java.io.File %) [live dir]))))

(deftest ^{:stratum 1} test-a-task-image-with-no-context-to-hash-is-not-built
  (testing "given a bundled Dockerfile missing when the context is read, which
            appears before a build would run → err :image-not-built, with no
            build and no id kept; given it missing again later → the same, not
            an id kept from before"
    (let [dir       (.toFile (java.nio.file.Files/createTempDirectory "miniforge-ctx-" (make-array java.nio.file.attribute.FileAttribute 0)))
          live      (io/file dir "Dockerfile.t")
          image     "docker.io/example/task:latest"
          calls     (atom [])
          kept      (atom {})
          appeared? (atom false)
          real-run-once oci-img/run-once-per-key!]
      (with-redefs [oci-img/task-runner-images {:t {:image image :dockerfile (.getAbsolutePath live)}}
                    oci-img/built-task-images  kept
                    oci-img/run-once-per-key!  (fn [in-flight k f]
                                                 ;; The Dockerfile appears once, after the context was read.
                                                 (when (compare-and-set! appeared? false true)
                                                   (spit live "FROM a\n"))
                                                 (real-run-once in-flight k f))
                    oci-run/run-runtime        (runtime-stub (atom #{}) calls digest true)]
        (let [first-r (oci-img/ensure-task-image! (docker) image)
              _       (io/delete-file live true)
              later   (oci-img/ensure-task-image! (docker) image)]
          (doseq [r [first-r later]]
            (is (= :image-not-built (get-in r [:error :code])))
            (is (= (messages/t :oci/image-not-built {:image image}) (get-in r [:error :message])))
            (is (= {:code :dockerfile-not-found :data {:path (.getAbsolutePath live)}}
                   (get-in r [:error :data :cause]))))))
      (is (= [] (builds @calls)))
      (is (= {} @kept))
      (run! #(.delete ^java.io.File %) [live dir]))))

(deftest ^{:stratum 1} test-a-failed-build-that-removes-its-iidfile-is-image-not-built
  (testing "given a failed build that removes its --iidfile, as Docker Buildx
            does → err :build-failed with the build's error, so a task image
            stays :image-not-built rather than throwing"
    (let [[_ {:keys [image dockerfile]}] (first oci-img/task-runner-images)
          stub (fn [_d & args]
                 (when (= "build" (first args)) (io/delete-file (nth args 2)))
                 {:exit 1 :out "" :err "buildx: failed"})]
      (with-redefs [oci-img/built-task-images (atom {})
                    oci-run/run-runtime       stub]
        (is (= :build-failed (:code (:error (oci-img/build-image! (docker) image dockerfile)))))
        (let [r (oci-img/ensure-task-image! (docker) image)]
          (is (= :image-not-built (get-in r [:error :code])))
          (is (str/includes? (pr-str (get-in r [:error :data :cause])) "buildx: failed"))
          (is (= dockerfile (get-in r [:error :data :dockerfile])) "the bundled Dockerfile, not its copy"))))))

(deftest ^{:stratum 1} test-a-task-image-by-another-spelling-is-built
  (testing "given a tag reference to a task image in another spelling → that
            task image: the catalog reference is built and the built id run,
            never the image present under the name"
    (let [[k {:keys [image]}] (first oci-img/task-runner-images)
          repository (oci-img/image-repository image)
          short-name (str/replace-first repository #"^docker\.io/" "")]
      (doseq [alias [repository short-name (str "index.docker.io/" short-name ":latest")]]
        (is (= k (oci-img/task-image-key alias)) alias)
        (let [calls (atom [])]
          (with-redefs [oci-img/built-task-images (atom {})
                        oci-run/run-runtime       (runtime-stub (atom #{alias}) calls digest true)]
            (is (oci-img/image-id? (:image (:data (oci-img/ensure-task-image! (docker) alias)))))
            (is (= [image] (builds @calls)) alias))))
      (doseq [other [(str repository ":other") (str "localhost/" short-name ":latest") (str repository "@" digest)]]
        (is (nil? (oci-img/task-image-key other)) other)))))

(deftest ^{:stratum 1} test-overlapping-ensures-of-a-task-image-build-it-once
  (testing "given an ensure that overlaps one building the same task image →
            it waits for that build and takes its id instead of building again"
    (let [[_ {:keys [image]}] (first oci-img/task-runner-images)
          calls   (atom [])
          stub    (runtime-stub (atom #{}) calls digest true)
          started (promise)
          release (promise)]
      (with-redefs [oci-img/built-task-images (atom {})
                    oci-run/run-runtime       (fn [d & args]
                                                (when (= "build" (first args)) (deliver started true) @release)
                                                (apply stub d args))]
        (let [first-ensure  (future (oci-img/ensure-task-image! (docker) image))
              _             (deref started 5000 nil)
              second-ensure (start-waiting! #(oci-img/ensure-task-image! (docker) image))]
          (deliver release true)
          (is (= (:image (:data @first-ensure)) (:image (:data (deref second-ensure 5000 nil)))))
          (is (= [image] (builds @calls))))))))

(deftest ^{:stratum 1} test-a-waiter-runs-itself-when-the-run-it-waits-on-is-interrupted
  (testing "given a waiter on a run → run-once-per-key! gives it that run's
            value, unless the run's thread was interrupted: then the waiter
            runs its own"
    (let [in-flight (atom {})
          release   (promise)
          leader    (start-waiting! #(oci-img/run-once-per-key! in-flight :k
                                                                (fn [] @release (.interrupt (Thread/currentThread)) :leader)))
          waiter    (start-waiting! #(oci-img/run-once-per-key! in-flight :k (constantly :waiter)))]
      (deliver release true)
      (is (= :leader (deref leader 5000 nil)))
      (is (= :waiter (deref waiter 5000 nil)))
      (is (= {} @in-flight)))))

(deftest ^{:stratum 1} test-a-waiter-on-a-run-that-throws-runs-once-more
  (testing "given a run that throws while a waiter waits on it → the throw stays
            with that run's caller and the waiter runs f once more; the
            abandoned entry is gone before the waiter wakes, so it does not
            try again in a loop"
    (let [in-flight (atom {})
          calls     (atom 0)
          checks    (atom 0)
          counting? (atom false)
          held?     (atom false)
          release   (promise)
          f         (fn [] (if (= 1 (swap! calls inc)) (do @release (throw (ex-info "leader failed" {}))) :ran))]
      ;; Every change to in-flight is checked once. The first removal is held
      ;; for 20 ms: a waiter told of the abandonment before it would find the
      ;; entry still there, and try again on each check. set-validator! checks
      ;; the current value too, so counting starts after it.
      (set-validator! in-flight (fn [runs]
                                  (when @counting?
                                    (swap! checks inc)
                                    (when (and (empty? runs) (compare-and-set! held? false true)) (Thread/sleep 20)))
                                  true))
      (reset! counting? true)
      (let [leader (start-waiting! #(try+ (oci-img/run-once-per-key! in-flight :k f)
                                          (catch Object _ (ex-message (:throwable &throw-context)))))
            waiter (start-waiting! #(oci-img/run-once-per-key! in-flight :k f))]
        (deliver release true)
        (is (= "leader failed" (deref leader 5000 nil)))
        (is (= :ran (deref waiter 5000 nil)))
        (is (= 2 @calls))
        (is (= 5 @checks) "the leader in, the waiter waiting, the leader out, the waiter in and out")
        (is (= {} @in-flight))))))

(deftest ^{:stratum 1} acquire-stops-on-a-task-image-that-is-not-built-test
  (testing "acquire-environment! on a task image whose build fails returns
            :image-not-built and creates no container; nothing is pulled"
    (let [[_ {:keys [image]}] (first oci-img/task-runner-images)
          calls    (atom [])
          created  (atom 0)
          executor (oci-cli/map->OciCliExecutor
                    {:descriptor (docker) :image image :git-remotes (atom {})})]
      (with-redefs [oci-img/built-task-images (atom {})
                    oci-run/run-runtime       (runtime-stub (atom #{}) calls digest false)
                    oci-ctr/create-container  (fn [& _] (swap! created inc) (result/ok {}))]
        (let [r (proto/acquire-environment! executor "abcd1234efgh" {:workdir "/workspace"})]
          (is (= :image-not-built (get-in r [:error :code])))
          (is (zero? @created))
          (is (= [] (pulls @calls))))))))

(deftest ^{:stratum 1} test-acquire-runs-the-task-image-it-built
  (testing "given a task image present under its name → acquire-environment!
            builds it, gives the gate that build's id and runs the capsule
            from it with no pull"
    (let [[_ {:keys [image]}] (first oci-img/task-runner-images)
          calls    (atom [])
          launched (atom nil)
          built    (atom {})
          executor (oci-cli/map->OciCliExecutor
                    {:descriptor (docker) :image image :git-remotes (atom {})})]
      (with-redefs [oci-img/built-task-images      built
                    oci-run/run-runtime            (runtime-stub (atom #{image}) calls digest true)
                    oci-img/image-env              (fn [_ _] {})
                    oci-ctr/create-container       (fn [_d container-name run-image & _]
                                                     (reset! launched run-image)
                                                     (result/ok {:container-name container-name}))
                    cap-git/bootstrap-workspace!   (fn [& _] (result/ok {}))
                    oci-img/container-image-digest (fn [_ _] nil)]
        (is (result/ok? (proto/acquire-environment! executor "abcd1234efgh" {:workdir "/workspace"})))
        (is (= [@launched] (vals @built)) "the capsule runs the id this process built")
        (is (not= digest @launched) "not the id of the image present under the name")
        (is (= [image] (builds @calls)))
        (is (= [] (pulls @calls)))))))

(deftest ^{:stratum 1} ensure-all-images-covers-every-task-runner-image-test
  (testing "ensure-all-images! returns each task-runner image key's result,
            passing :force? through"
    (let [seen (atom [])]
      (with-redefs [oci-img/ensure-image! (fn [_ k & {:keys [force?]}] (swap! seen conj [k force?]) (result/ok {:image k}))]
        (is (= (set (keys oci-img/task-runner-images))
               (set (keys (oci-cli/ensure-all-images! (docker) :force? true)))))
        (is (every? (fn [[_ force?]] (true? force?)) @seen))))))
