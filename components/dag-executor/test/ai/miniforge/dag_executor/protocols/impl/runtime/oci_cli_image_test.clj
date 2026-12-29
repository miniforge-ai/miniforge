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
   are never pulled."
  (:require
   [ai.miniforge.dag-executor.protocols.executor :as proto]
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.images :as images]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli :as oci-cli]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.container :as oci-ctr]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.image :as oci-img]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :as oci-run]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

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
   Inspect of a present image prints `id`; a pull makes its image present;
   a build makes its image present when `build-ok?`, and fails otherwise."
  [present calls id build-ok?]
  (fn [_d & args]
    (let [args (vec args)]
      (swap! calls conj args)
      (case (first args)
        "image" {:exit (if (contains? @present (nth args 2)) 0 1) :out (str id "\n")}
        "pull"  (do (swap! present conj (second args)) {:exit 0 :out ""})
        "build" (if build-ok?
                  (do (swap! present conj (nth args 2)) {:exit 0 :out ""})
                  {:exit 1 :out "" :err "build failed"})
        {:exit 0 :out ""}))))

(defn- ^{:stratum 0} pulls
  "The pull argvs among `calls`."
  [calls]
  (filterv #(= "pull" (first %)) calls))

(deftest ^{:stratum 0} buildable-catalog-entries-are-tagged-test
  (testing "every images.edn entry with a :dockerfile names its image by tag,
            since a build names the image it makes by tag"
    (doseq [[k {:keys [image dockerfile]}] @images/images
            :when dockerfile]
      (is (not (str/includes? image "@")) k)
      (is (re-find #":[^/:]+$" image) k))))

(deftest ^{:stratum 0} test-the-identity-template-reads-the-inspect-results-own-fields
  (testing "given the identity template → it names the Go field .ID, not the JSON key .Id, which sends the Docker CLI
            to its JSON fallback, and reads the label only inside `with .Labels`; Docker runs it in CI's executor-test"
    (is (str/starts-with? oci-img/identity-inspect-format "{{.ID}}"))
    (is (not (str/includes? oci-img/identity-inspect-format ".Id")))
    (is (str/includes? oci-img/identity-inspect-format "{{with .Labels}}{{index . \"ai.miniforge.sidecar\"}}{{end}}"))))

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
    (doseq [[_ {:keys [image]}] oci-img/buildable-images]
      (let [calls (atom [])]
        (with-redefs [oci-run/run-runtime (runtime-stub (atom #{}) calls digest true)]
          (is (nil? (:digest (oci-img/resolve-image! (docker) image))) image)
          (is (= [] (pulls @calls)) image))))))

(deftest ^{:stratum 1} resolve-image-digest-never-pulls-a-pinned-task-image-test
  (testing "a task image is never pulled, even when images.edn pins it by digest"
    (let [pinned (str "docker.io/example/task@" digest)
          calls  (atom [])]
      (with-redefs [oci-img/buildable-images {:pinned {:image pinned :dockerfile "Dockerfile.t"}}
                    oci-run/run-runtime        (runtime-stub (atom #{}) calls digest true)]
        (is (nil? (oci-img/resolve-image! (docker) pinned)))
        (is (= [] (pulls @calls)))))))

(deftest ^{:stratum 1} resolve-image-digest-never-pulls-a-digest-of-a-task-repository-test
  (testing "a digest reference to a task image's repository is never pulled,
            though the catalog lists that repository by tag, under any of
            Docker Hub's host names"
    (doseq [[_ {:keys [image]}] oci-img/buildable-images
            host                ["docker.io" "index.docker.io" "registry-1.docker.io"
                                 "registry.hub.docker.com" "Docker.IO" "registry-1.docker.io:443"
                                 "docker.io:443"]]
      (let [path   (subs (oci-img/image-repository image) (count "docker.io/"))
            pinned (str host "/" path "@" digest)
            calls  (atom [])]
        (is (= image (oci-img/task-repository-image pinned)) pinned)
        (with-redefs [oci-run/run-runtime (runtime-stub (atom #{}) calls digest true)]
          (is (nil? (oci-img/resolve-image! (docker) pinned)) pinned)
          (is (= [] (pulls @calls)) pinned))))))

(deftest ^{:stratum 1} resolve-image-digest-never-pulls-a-zero-padded-port-test
  (testing "a port with a leading zero, which a client reads as the same
            port, is outside the allowlist, so it is never pulled, whether
            the repository is a task image's or not"
    (doseq [[_ {:keys [image]}] oci-img/buildable-images
            host                ["docker.io:0443" "registry-1.docker.io:00443"]]
      (let [path   (subs (oci-img/image-repository image) (count "docker.io/"))
            pinned (str host "/" path "@" digest)
            calls  (atom [])]
        (is (not (oci-img/pullable-reference? pinned)) pinned)
        (with-redefs [oci-run/run-runtime (runtime-stub (atom #{}) calls digest true)]
          (is (nil? (oci-img/resolve-image! (docker) pinned)) pinned)
          (is (= [] (pulls @calls)) pinned))))
    (let [calls  (atom [])
          pinned (str "ghcr.io:0443/example/tool@" digest)]
      (with-redefs [oci-run/run-runtime (runtime-stub (atom #{}) calls digest true)]
        (is (nil? (oci-img/resolve-image! (docker) pinned)))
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
          (oci-img/resolve-image! (docker) image)
          (is (= (if pulled? [["pull" image]] []) (pulls @calls)) image))))))

(deftest ^{:stratum 1} task-repository-under-a-turkish-locale-is-never-pulled-test
  (testing "the host folds in the root locale, so Docker.IO is docker.io under
            a Turkish default locale, where I lower-cases to a dotless i"
    (let [default (java.util.Locale/getDefault)
          [_ {:keys [image]}] (first oci-img/buildable-images)
          pinned  (str "Docker.IO/" (subs (oci-img/image-repository image) (count "docker.io/")) "@" digest)
          calls   (atom [])]
      (try
        (java.util.Locale/setDefault (java.util.Locale/forLanguageTag "tr-TR"))
        (is (= image (oci-img/task-repository-image pinned)))
        (with-redefs [oci-run/run-runtime (runtime-stub (atom #{}) calls digest true)]
          (is (nil? (oci-img/resolve-image! (docker) pinned)))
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
    (doseq [[_ {:keys [image]}] oci-img/buildable-images]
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
            (is (= resolved (:digest (oci-img/resolve-image! (docker) image))) image)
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
  (testing "build-image! tags the image, names the Dockerfile and sends its
            directory as the context; a failed build and a missing Dockerfile
            are errors"
    (let [f    (java.io.File/createTempFile "Dockerfile" ".t")
          args (atom nil)]
      (.deleteOnExit f)
      (with-redefs [oci-run/run-runtime (fn [_d & a] (reset! args (vec a)) {:exit 0 :out ""})]
        (is (= {:image "img:1" :dockerfile (.getAbsolutePath f) :built? true}
               (:data (oci-img/build-image! (docker) "img:1" (.getAbsolutePath f)))))
        (is (= ["build" "-t" "img:1" "-f" (.getAbsolutePath f) (.getParent f)] @args)))
      (with-redefs [oci-run/run-runtime (fn [& _] {:exit 1 :out "" :err "bad"})]
        (let [{:keys [code message data]} (:error (oci-img/build-image! (docker) "img:1" (.getAbsolutePath f)))]
          (is (= :build-failed code))
          (is (= (messages/t :oci/image-build-failed {:image "img:1" :dockerfile (.getAbsolutePath f)}) message))
          (is (= {:image "img:1" :dockerfile (.getAbsolutePath f) :error "bad"} data)))))
    (let [{:keys [code message data]} (:error (oci-img/build-image! (docker) "img:1" "no/such/Dockerfile"))]
      (is (= :dockerfile-not-found code))
      (is (= (messages/t :oci/dockerfile-not-found {:path "no/such/Dockerfile"}) message))
      (is (= {:path "no/such/Dockerfile"} data)))))

(deftest ^{:stratum 1} buildable-entry-given-by-digest-is-refused-unbuilt-test
  (testing "ensure-task-image! and ensure-image! refuse a buildable entry given
            by digest with :image-ref-not-buildable, without a build or pull"
    (let [pinned (str "docker.io/example/task@" digest)
          calls  (atom [])]
      (with-redefs [oci-img/buildable-images {:pinned {:image pinned :dockerfile "Dockerfile.t"}}
                    oci-run/run-runtime        (runtime-stub (atom #{}) calls digest true)]
        (doseq [r [(oci-img/ensure-task-image! (docker) pinned)
                   (oci-img/ensure-image! (docker) :pinned)
                   (oci-img/ensure-image! (docker) :pinned :force? true)]]
          (is (= :image-ref-not-buildable (:code (:error r))))
          (is (= (messages/t :oci/buildable-image-pinned {:image pinned}) (:message (:error r)))))
        (is (= [] @calls))))))

(deftest ^{:stratum 1} ensure-image-test
  (testing "an existing image is not rebuilt unless forced; an unknown key is an error"
    (let [[k {:keys [image]}] (first oci-img/buildable-images)
          built (atom [])]
      (with-redefs [oci-img/image-exists? (fn [_ _] true)
                    oci-img/build-image!  (fn [_ img df] (swap! built conj [img df]) (result/ok {:built? true}))]
        (is (= {:image image :dockerfile (:dockerfile (get oci-img/buildable-images k))
                :built? false :existed? true}
               (:data (oci-img/ensure-image! (docker) k))))
        (is (empty? @built))
        (is (:built? (:data (oci-img/ensure-image! (docker) k :force? true))))
        (is (= [image] (map first @built))))
      (let [r (oci-img/ensure-image! (docker) :no-such-key)]
        (is (= :unknown-image-key (:code (:error r))))
        (is (string? (:message (:error r))))
        (is (str/includes? (:message (:error r)) ":no-such-key"))
        (is (= :no-such-key (get-in r [:error :data :key])))))))

(deftest ^{:stratum 1} test-a-sidecar-image-is-built-here-and-never-pulled
  (testing "given the git helper, a sidecar → ensure-image! builds it, and its reference is a key built here (task-image-key), so never pulled"
    (let [image (get-in oci-img/buildable-images [:git-helper :image])
          built (atom [])]
      (with-redefs [oci-img/image-exists? (fn [_ _] false)
                    oci-img/build-image!  (fn [_ img df] (swap! built conj [img df]) (result/ok {:built? true}))]
        (is (result/ok? (oci-img/ensure-image! (docker) :git-helper)))
        (is (= [[image "executor/docker/Dockerfile.git-helper"]] @built))
        (is (= :git-helper (oci-img/task-image-key image)))))))

(deftest ^{:stratum 1} test-a-sidecar-image-is-refused-as-a-tasks-image
  (testing "given the git helper's image by its tag, another tag or a digest, present locally or not →
            :sidecar-image naming it, with no runtime call"
    (let [image (get-in oci-img/buildable-images [:git-helper :image])
          repo  (oci-img/image-repository image)]
      (doseq [ref     [image (str repo ":v2") (str repo "@" digest)]
              present [#{} #{ref}]]
        (let [calls (atom [])]
          (with-redefs [oci-run/run-runtime (runtime-stub (atom present) calls digest true)]
            (let [r (oci-img/ensure-task-image! (docker) ref)]
              (is (= :sidecar-image (get-in r [:error :code])) ref)
              (is (= (messages/t :oci/sidecar-image-refused {:image ref}) (get-in r [:error :message])) ref)
              (is (= [] @calls) ref))))))))

(deftest ^{:stratum 1} test-an-images-identity-is-its-digest-and-sidecar-label
  (testing "given one inspect printing the image id and the sidecar label → both; with an empty label line or
            none → no label; a label value with a line break before or after it, or a blank → that value whole; a
            failed inspect → nil"
    (doseq [[out exit identity] [[(str digest "\ngit-helper\n") 0 {:digest digest :sidecar "git-helper"}]
                                 [(str digest "\n\n") 0 {:digest digest :sidecar nil}]
                                 [(str digest "\n") 0 {:digest digest :sidecar nil}]
                                 [(str digest "\n\ngit-helper\n") 0 {:digest digest :sidecar "\ngit-helper"}]
                                 [(str digest "\ngit-helper\nmore\n") 0 {:digest digest :sidecar "git-helper\nmore"}]
                                 [(str digest "\n \n") 0 {:digest digest :sidecar " "}]
                                 ["" 1 nil]]]
      (let [calls (atom [])]
        (with-redefs [oci-run/run-runtime (fn [_d & args] (swap! calls conj (vec args)) {:exit exit :out out})]
          (is (= identity (oci-img/image-identity (docker) "img:1")) out)
          (is (= [["image" "inspect" "img:1" "--format" oci-img/identity-inspect-format]] @calls) out))))))

(deftest ^{:stratum 1} test-an-interrupt-that-ends-the-image-check-starts-no-build
  (testing "given an `image inspect` that an interrupt ends, with exit 130 and the interrupt set → :interrupted naming
            the image, and no build"
    (let [calls (atom [])
          image (get-in oci-img/buildable-images [:git-helper :image])]
      (with-redefs [oci-run/run-runtime (fn [_d & args]
                                          (swap! calls conj (vec (take 2 args)))
                                          (.interrupt (Thread/currentThread))
                                          {:exit 130 :out "" :err "interrupted"})]
        (let [r (try (oci-img/ensure-image! (docker) :git-helper) (finally (Thread/interrupted)))]
          (is (= :interrupted (get-in r [:error :code])))
          (is (str/includes? (get-in r [:error :message]) image))
          (is (= [["image" "inspect"]] @calls)))))))

(deftest ^{:stratum 1} ensure-task-image-builds-and-never-pulls-test
  (testing "a missing task image is built and never pulled; a present one is
            not rebuilt; an image that is not a task image is left to
            resolve-image!"
    (let [[_ {:keys [image]}] (first oci-img/buildable-images)]
      (doseq [[ref present built] [[image #{}      [image]]
                                   [image #{image} []]
                                   ["docker.io/library/alpine:latest" #{} []]]]
        (let [calls (atom [])]
          (with-redefs [oci-run/run-runtime (runtime-stub (atom present) calls digest true)]
            (is (result/ok? (oci-img/ensure-task-image! (docker) ref)) ref)
            (is (= built (keep #(when (= "build" (first %)) (nth % 2)) @calls)) ref)
            (is (= [] (pulls @calls)) ref)))))))

(deftest ^{:stratum 1} ensure-task-image-failed-build-is-image-not-built-test
  (testing "a task image whose build fails is err :image-not-built, whose
            message names the image and says it must be built locally; it is
            not pulled"
    (let [[_ {:keys [image]}] (first oci-img/buildable-images)
          calls (atom [])]
      (with-redefs [oci-run/run-runtime (runtime-stub (atom #{}) calls digest false)]
        (let [r       (oci-img/ensure-task-image! (docker) image)
              message (get-in r [:error :message])]
          (is (= :image-not-built (get-in r [:error :code])))
          (is (= (messages/t :oci/image-not-built {:image image}) message))
          (is (str/includes? message image))
          (is (str/includes? message "ensure-image!"))
          (is (str/includes? message "never pulled"))
          (is (= :build-failed (get-in r [:error :data :cause :code])))
          (is (= [] (pulls @calls))))))))

(deftest ^{:stratum 1} acquire-stops-on-a-task-image-that-is-not-built-test
  (testing "acquire-environment! on a task image whose build fails returns
            :image-not-built and creates no container; nothing is pulled"
    (let [[_ {:keys [image]}] (first oci-img/buildable-images)
          calls    (atom [])
          created  (atom 0)
          executor (oci-cli/map->OciCliExecutor
                    {:descriptor (docker) :image image :git-remotes (atom {})})]
      (with-redefs [oci-run/run-runtime      (runtime-stub (atom #{}) calls digest false)
                    oci-ctr/create-container (fn [& _] (swap! created inc) (result/ok {}))]
        (let [r (proto/acquire-environment! executor "abcd1234efgh" {:workdir "/workspace"})]
          (is (= :image-not-built (get-in r [:error :code])))
          (is (zero? @created))
          (is (= [] (pulls @calls))))))))

(deftest ^{:stratum 1} ensure-all-images-covers-every-task-runner-image-test
  (testing "ensure-all-images! returns each task-runner image key's result,
            passing :force? through"
    (let [seen (atom [])]
      (with-redefs [oci-img/ensure-image! (fn [_ k & {:keys [force?]}] (swap! seen conj [k force?]) (result/ok {:image k}))]
        (is (= (set (keys oci-img/buildable-images))
               (set (keys (oci-cli/ensure-all-images! (docker) :force? true)))))
        (is (every? (fn [[_ force?]] (true? force?)) @seen))))))
