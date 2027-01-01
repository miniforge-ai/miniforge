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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-image-test
  "The gateway image (N11-delta-2 §8.3): built from the bundled Dockerfile
   alone, run only by the id the build wrote, kept for the process while
   the store still holds it."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.images :as images]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.acquisition :as acq]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway :as gateway]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-image :as gateway-image]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :as process]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.session-files :as session-files]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.throwables :as throwables]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing use-fixtures]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} podman (descriptor/make-descriptor {:runtime-kind :podman}))

(def ^{:stratum 0} id (str "sha256:" (apply str (repeat 64 "b"))))

(defn- ^{:stratum 0} fake-build
  "A `run-runtime-timed` that records each build's args and the context's
   files, and writes `iid-text` to the `--iidfile` path when given one. An
   `image inspect` finds an image when `present` holds true, which a build
   that exits 0 sets, as a build puts its image in the store. A build first
   waits up to 5 s on `gate` when given one."
  ([calls exit iid-text] (fake-build calls exit iid-text (atom true) nil))
  ([calls exit iid-text present gate]
   (fn [_timeout _descriptor & args]
     (if (= ["image" "inspect"] (take 2 args))
       {:exit (if @present 0 1) :out "" :err ""}
       (let [ctx (io/file (last args))]
         (some-> gate (deref 5000 nil))
         (swap! calls conj {:args (vec args) :context (sort (map #(.getName ^java.io.File %) (.listFiles ctx)))})
         (when iid-text
           (spit (second (drop-while #(not= "--iidfile" %) args)) iid-text))
         (when (zero? exit) (reset! present true))
         {:exit exit :out "" :err (if (zero? exit) "" "FAKE build error\n")})))))

(defn- ^{:stratum 0} interrupted-command
  "A `run-runtime-timed` an interrupt ends, as the real one returns: exit
   130 with the thread's interrupt flag set again."
  [& _]
  (.interrupt (Thread/currentThread))
  {:exit 130 :out "" :err "FAKE interrupted"})

(defn- ^{:stratum 0} ensure!
  "`ensure-image!` with a wait no fake build outlasts."
  [descriptor]
  (gateway-image/ensure-image! descriptor 5000 gateway/default-build-timeout-ms))

(defn- ^{:stratum 0} instructions
  "The lines of the bundled Dockerfile for `image-key` that start with
   `keyword`."
  [image-key keyword]
  (filter #(str/starts-with? % keyword)
          (str/split-lines (slurp (io/resource (images/dockerfile image-key))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-iidfile-text-gives-a-prefixed-id
  (is (= id (gateway-image/image-id (str id "\n"))))
  (is (= id (gateway-image/image-id (apply str (repeat 64 "B")))) "a bare id is prefixed and lowercased")
  (doseq [bad ["" "sha256:abc" "docker.io/miniforge/task-gateway:latest" nil]]
    (is (nil? (gateway-image/image-id bad)) (pr-str bad))))

(deftest ^{:stratum 1} test-the-first-call-builds-and-later-calls-reuse-the-id
  (let [calls (atom [])]
    (with-redefs [process/run-runtime-timed (fake-build calls 0 (str id "\n"))]
      (is (= {:image id :built? true} (:data (ensure! podman))))
      (is (= {:image id :built? false} (:data (ensure! podman))))
      (let [[{:keys [args context]} & more] @calls
            ctx (last args)]
        (is (nil? more) "one build")
        (is (= ["Dockerfile"] context) "the context holds the Dockerfile alone")
        (is (= ["build" "--iidfile"] (take 2 args)))
        (is (= ["-t" "docker.io/miniforge/task-gateway:latest" "-f" (str ctx "/Dockerfile") ctx]
               (drop 3 args)))
        (is (not (.exists (io/file ctx))) "the build's directory is removed")))
    (testing "another runtime kind, or another executable of it, builds its own"
      (with-redefs [process/run-runtime-timed (fake-build calls 0 id)]
        (is (:built? (:data (ensure! (descriptor/make-descriptor {:runtime-kind :docker})))))
        (is (:built? (:data (ensure! (descriptor/make-descriptor {:runtime-kind :podman
                                                                  :executable   "/opt/other/podman"})))))))))

(deftest ^{:stratum 1} test-another-image-key-builds-and-keeps-its-own-id
  (testing "given the gateway's image built, then the git helper's → each built once from its own Dockerfile and
            tag, each kept under its own key, and the gateway's call reuses its id with the same argv as before"
    (let [calls     (atom [])
          helper-id (str "sha256:" (apply str (repeat 64 "e")))
          ids       (atom [id helper-id])]
      (with-redefs [process/run-runtime-timed
                    (let [build (fake-build calls 0 nil)]
                      (fn [timeout descriptor & args]
                        (when (= "build" (first args))
                          (spit (second (drop-while #(not= "--iidfile" %) args)) (first @ids))
                          (swap! ids rest))
                        (apply build timeout descriptor args)))]
        (is (= {:image id :built? true} (:data (ensure! podman))))
        (is (= {:image helper-id :built? true}
               (:data (gateway-image/ensure-image! podman :git-helper 5000 gateway/default-build-timeout-ms))))
        (is (= {:image id :built? false} (:data (ensure! podman))))
        (is (= {:image helper-id :built? false}
               (:data (gateway-image/ensure-image! podman :git-helper 5000 gateway/default-build-timeout-ms))))
        (let [[gw hp & more] @calls]
          (is (nil? more) "two builds")
          (is (= ["-t" (images/image :gateway)] (take 2 (drop 3 (:args gw)))))
          (is (= ["-t" (images/image :git-helper)] (take 2 (drop 3 (:args hp))))))
        (is (= #{:gateway :git-helper} (set (map first (keys @gateway-image/built-ids)))))))))

(deftest ^{:stratum 1} test-an-image-already-tagged-with-the-gateways-name-is-never-used
  (testing "given an image tagged with the gateway's name before the first call → the build's id, and no lookup by name"
    (let [calls  (atom [])
          looked (atom [])
          build  (fake-build calls 0 id)]
      (with-redefs [process/run-runtime-timed
                    (fn [timeout descriptor & args]
                      (if (= ["image" "inspect"] (take 2 args))
                        (do (swap! looked conj (nth args 2))
                            {:exit 0 :out (str "sha256:" (apply str (repeat 64 "c"))) :err ""})
                        (apply build timeout descriptor args)))]
        (is (= {:image id :built? true} (:data (ensure! podman))) "the first call builds whatever the store holds")
        (is (= {:image id :built? false} (:data (ensure! podman))))
        (is (= 1 (count @calls)))
        (is (= [id id] @looked) "every lookup is of the build's own id: once it ends, then on reuse")))))

(deftest ^{:stratum 1} test-a-kept-id-the-store-no-longer-holds-is-built-again
  (let [calls   (atom [])
        present (atom true)]
    (with-redefs [process/run-runtime-timed (fake-build calls 0 id present nil)]
      (ensure! podman)
      (reset! present false)
      (is (= {:image id :built? true} (:data (ensure! podman))) "a removed image is built again")
      (is (= 2 (count @calls)))
      (reset! present true)
      (is (= {:image id :built? false} (:data (ensure! podman))) "an image the store holds is reused")
      (is (= 2 (count @calls))))))

(deftest ^{:stratum 1} test-a-caller-paused-after-its-lookup-uses-the-build-that-ended-meanwhile
  (let [calls  (atom [])
        claim  gateway-image/claim!
        first? (atom true)
        paused (promise)
        resume (promise)]
    (with-redefs [process/run-runtime-timed (fake-build calls 0 id)
                  gateway-image/claim!      (fn [k kept build]
                                              (when (compare-and-set! first? true false)
                                                (deliver paused true)
                                                (deref resume 5000 nil))
                                              (claim k kept build))]
      (let [slow (future (ensure! podman))]
        (is (deref paused 5000 false) "the first caller paused at its claim")
        (is (= {:image id :built? true} (:data (ensure! podman))) "the other caller builds")
        (deliver resume true)
        (is (= {:image id :built? false} (:data (deref slow 5000 nil))) "the paused caller uses that id")
        (is (= 1 (count @calls)) "one build")))))

(deftest ^{:stratum 1} test-a-stale-entry-does-not-drop-a-rebuild-of-the-same-id
  (let [calls   (atom [])
        present (atom true)]
    (with-redefs [process/run-runtime-timed (fake-build calls 0 id present nil)]
      (ensure! podman)
      (let [[k stale] (first @gateway-image/built-ids)]
        (reset! present false)
        (ensure! podman)
        (reset! present true)
        (is (= ::gateway-image/changed
               (gateway-image/claim! k stale #(throw (AssertionError. "FAKE a second build")))))
        (is (= {:image id} (get @gateway-image/built-ids k)) "the rebuilt entry stays")
        (is (= 2 (count @calls)))))))

(deftest ^{:stratum 1} test-an-acquisition-that-outwaits-the-build-is-refused-and-the-build-goes-on
  (let [calls (atom [])
        gate  (promise)]
    (with-redefs [process/run-runtime-timed (fake-build calls 0 id (atom true) gate)]
      (doseq [_ (range 2)]
        (let [r (gateway-image/ensure-image! podman 10 gateway/default-build-timeout-ms)]
          (is (= :egress/gateway-image-building (get-in r [:error :code])))
          (is (str/includes? (get-in r [:error :message]) "still building after 10 ms"))
          (is (str/includes? (get-in r [:error :message]) "Retry the run"))))
      (is (= 1 (count @gateway-image/builds)) "the second acquisition waited on the first one's build")
      (let [running (val (first @gateway-image/builds))]
        (deliver gate true)
        (is (= id (get-in @running [:data :image])) "the build went on to its end"))
      (is (= {:image id :built? false} (:data (ensure! podman))) "a later acquisition uses the id it kept")
      (is (= 1 (count @calls)) "one build")
      (is (empty? @gateway-image/builds)))))

(deftest ^{:stratum 1} test-a-failed-build-is-refused-and-not-kept
  (doseq [[exit iid-text text] [[1 (str id "\n") "FAKE build error"]
                                [0 nil "no image id"]
                                [0 "not an id" "no image id"]]]
    (let [calls (atom [])]
      (with-redefs [process/run-runtime-timed (fake-build calls exit iid-text)]
        (let [r (ensure! podman)]
          (is (= :egress/gateway-image-failed (get-in r [:error :code])) (pr-str exit iid-text))
          (is (str/includes? (get-in r [:error :message]) text))
          (is (str/includes? (get-in r [:error :message]) "before anything was created")))
        (ensure! podman)
        (is (= 2 (count @calls)) "the next acquisition builds again")))))

(deftest ^{:stratum 1} test-a-build-that-throws-is-refused-and-not-kept
  (let [starts (atom 0)]
    (with-redefs [process/run-runtime-timed (fn [& _]
                                              (swap! starts inc)
                                              (throw (java.io.IOException. "FAKE cannot start the runtime")))]
      (let [r (ensure! podman)]
        (is (= :egress/gateway-image-failed (get-in r [:error :code])))
        (is (str/includes? (get-in r [:error :message]) "FAKE cannot start the runtime")))
      (is (empty? @gateway-image/builds))
      (ensure! podman)
      (is (= 2 @starts) "the next acquisition builds again"))))

(deftest ^{:stratum 1} test-an-interrupted-lookup-propagates-and-keeps-the-id
  (let [calls (atom [])]
    (with-redefs [process/run-runtime-timed (fake-build calls 0 id)]
      (ensure! podman))
    (let [kept     @gateway-image/built-ids
          [e flag] (with-redefs [process/run-runtime-timed interrupted-command]
                     [(try (ensure! podman) nil (catch InterruptedException e e)) (Thread/interrupted)])]
      (testing "given an image inspect an interrupt ends → the interrupt propagates, its flag set"
        (is (instance? InterruptedException e))
        (is flag))
      (testing "given the same lookup → the kept id stays and no build starts"
        (is (= kept @gateway-image/built-ids))
        (is (empty? @gateway-image/builds))
        (is (= 1 (count @calls)))))))

(deftest ^{:stratum 1} test-an-interrupted-build-propagates-and-removes-its-directory
  (let [dirs     (atom [])
        [e flag] (with-redefs [process/run-runtime-timed (fn [t d & args]
                                                           (swap! dirs conj (.getParentFile (io/file (last args))))
                                                           (apply interrupted-command t d args))]
                   [(try (gateway-image/build! podman (.getBytes "FROM scratch\n") gateway/default-build-timeout-ms) nil
                         (catch InterruptedException e e))
                    (Thread/interrupted)])]
    (testing "given a build an interrupt ends → it throws the interrupt, its flag set, not a build failure"
      (is (instance? InterruptedException e))
      (is flag))
    (testing "given the same build → its context directory is removed"
      (is (= 1 (count @dirs)))
      (is (not (.exists ^java.io.File (first @dirs)))))))

(deftest ^{:stratum 1} test-a-joined-build-from-another-store-is-refused-then-built-there
  (let [store          (atom :a)
        stores         (atom #{})
        builds-run     (atom 0)
        gate           (promise)
        claim          gateway-image/claim!
        claims         (atom 0)
        second-claimed (promise)
        first-read     (promise)]
    (with-redefs [process/run-runtime-timed (fn [_t _d & args]
                                              (if (= ["image" "inspect"] (take 2 args))
                                                {:exit (if (@stores @store) 0 1) :out "" :err ""}
                                                (let [in @store]
                                                  (when (= 1 (swap! builds-run inc))
                                                    (deliver first-read true)
                                                    (deref gate 5000 nil))
                                                  (spit (second (drop-while #(not= "--iidfile" %) args)) id)
                                                  (swap! stores conj in)
                                                  {:exit 0 :out "" :err ""})))
                  gateway-image/claim!      (fn [k kept build]
                                              (let [f (claim k kept build)]
                                                (when (= 2 (swap! claims inc)) (deliver second-claimed true))
                                                f))]
      (is (= :egress/gateway-image-building (get-in (gateway-image/ensure-image! podman 10 gateway/default-build-timeout-ms) [:error :code]))
          "the first acquisition leaves its build running in store a")
      (is (deref first-read 5000 false) "the first build has read store a before the store changes")
      (reset! store :b)
      (let [joined (future (ensure! podman))]
        (deref second-claimed 5000 nil)
        (deliver gate true)
        (testing "given a build that ran in store a, joined from store b → refused, since b lacks its id, with the
                  same code, message and :reason as before, and :reason-code naming it apart from its text"
          (let [r      (deref joined 5000 nil)
                reason (messages/t :gateway/image-not-in-store)]
            (is (= :egress/gateway-image-failed (get-in r [:error :code])))
            (is (= (messages/t :gateway/image-failed {:reason reason}) (get-in r [:error :message])))
            (is (= {:reason reason :reason-code gateway-image/not-in-store-code} (get-in r [:error :data])))
            (is (gateway-image/not-in-store? r))
            (is (not (gateway-image/not-in-store? (assoc-in r [:error :data :reason-code] nil)))
                "the text alone does not make it one")))
        (testing "given the next acquisition in store b → it builds there and gets the id"
          (is (= {:image id :built? true} (:data (ensure! podman))))
          (is (= 2 @builds-run)))))))

(deftest ^{:stratum 1} test-the-build-runs-for-at-most-the-ceiling-it-is-given
  (let [limits (atom [])
        build  (fake-build (atom []) 0 id)]
    (with-redefs [process/run-runtime-timed (fn [ms d & args]
                                              (when (= "build" (first args)) (swap! limits conj ms))
                                              (apply build ms d args))]
      (testing "given a build ceiling of 1800000 ms → the build's runtime command runs for at most 1800000 ms"
        (is (result/ok? (gateway-image/ensure-image! podman 5000 1800000)))
        (is (= [1800000] @limits))))))

(deftest ^{:stratum 1} test-an-error-in-the-build-propagates-and-is-not-kept
  (with-redefs [process/run-runtime-timed (fn [& _] (throw (AssertionError. "FAKE fatal")))]
    (let [e (is (thrown? java.util.concurrent.ExecutionException (ensure! podman)))]
      (is (instance? AssertionError (some-> e .getCause)))))
  (is (empty? @gateway-image/builds)))

(deftest ^{:stratum 1} test-a-failed-cleanup-does-not-hide-the-builds-error
  (let [delete session-files/delete-tree!]
    (with-redefs [process/run-runtime-timed  (fn [& _] (throw (AssertionError. "FAKE fatal")))
                  session-files/delete-tree! (fn [dir]
                                               (delete dir)
                                               (throw (java.io.IOException. "FAKE cannot delete")))]
      (let [e (is (thrown? java.util.concurrent.ExecutionException (ensure! podman)))]
        (is (instance? AssertionError (some-> e .getCause)))
        (is (= ["FAKE cannot delete"] (map ex-message (some-> e .getCause .getSuppressed))))
        (testing "given a build Error whose directory delete throws → that delete's throw marked as a cleanup's"
          (is (= ["java.io.IOException"]
                 (keep #(::acq/cleanup-throw (ex-data %)) (throwables/suppressed-tree (.getCause e)))))))))
  (is (empty? @gateway-image/builds)))

(deftest ^{:stratum 1} test-an-error-in-the-cleanup-after-a-build-propagates-marked
  (let [delete session-files/delete-tree!
        thrown (fn [exit iid]
                 (with-redefs [process/run-runtime-timed  (fake-build (atom []) exit iid)
                               session-files/delete-tree! (fn [dir]
                                                            (delete dir)
                                                            (throw (AssertionError. "FAKE disk")))]
                   (some-> (is (thrown? java.util.concurrent.ExecutionException (ensure! podman))) .getCause)))]
    (testing "given a build that succeeds and a directory delete that throws an Error → that Error, marked as a cleanup's"
      (let [t (thrown 0 id)]
        (is (= "FAKE disk" (some-> t ex-message)))
        (is (= ["java.lang.AssertionError"]
               (keep #(::acq/cleanup-throw (ex-data %)) (throwables/suppressed-tree t))))
        (is (empty? (acq/attached-outcomes t)) "an ok build is not attached")))
    (testing "given a build that fails and a directory delete that throws an Error → that Error, carrying the build's failure"
      (let [t (thrown 1 nil)]
        (is (= "FAKE disk" (some-> t ex-message)))
        (is (= [:egress/gateway-image-failed] (map #(get-in % [:error :code]) (acq/attached-outcomes t))))
        (is (str/includes? (get-in (first (acq/attached-outcomes t)) [:error :message]) "FAKE build error"))
        (is (= ["java.lang.AssertionError"]
               (keep #(::acq/cleanup-throw (ex-data %)) (throwables/suppressed-tree t)))))))
  (is (empty? @gateway-image/builds)))

(deftest ^{:stratum 1} test-a-failed-cleanup-keeps-a-returned-build-failure
  (let [delete session-files/delete-tree!]
    (with-redefs [process/run-runtime-timed  (fake-build (atom []) 1 nil)
                  session-files/delete-tree! (fn [dir]
                                               (delete dir)
                                               (throw (java.io.IOException. "FAKE cannot delete")))]
      (let [r (ensure! podman)]
        (is (= :egress/gateway-image-failed (get-in r [:error :code])))
        (is (str/includes? (get-in r [:error :message]) "FAKE build error") "the build's reason")
        (is (= "FAKE cannot delete" (get-in r [:error :data :cleanup])))))))

(deftest ^{:stratum 1} test-a-build-stores-its-id-under-the-claim-lock
  ;; The build's thread is BLOCKED once it waits to enter the lock this
  ;; test holds, so the check below runs after its attempt to store. The
  ;; wait for that state is this file's one poll, bounded at 5000 reads a
  ;; millisecond apart: no event signals a thread's state.
  (let [worker  (promise)
        proceed (promise)
        k       [:podman "podman" "fake-sha"]
        running (gateway-image/claim! k nil (fn []
                                              (deliver worker (Thread/currentThread))
                                              (deref proceed 5000 nil)
                                              (result/ok {:image id})))
        ^Thread w (deref worker 1000 nil)]
    (locking gateway-image/builds
      (deliver proceed true)
      (is (loop [n 0]
            (cond (= "BLOCKED" (str (.getState w))) true
                  (< n 5000)                        (do (Thread/sleep 1) (recur (inc n)))
                  :else                             false))
          "the build waits on the claim lock")
      (is (nil? (get @gateway-image/built-ids k)) "the id waits for the lock")
      (is (contains? @gateway-image/builds k)))
    (is (= id (get-in (deref running 1000 nil) [:data :image])))
    (is (= {:image id} (get @gateway-image/built-ids k)))
    (is (empty? @gateway-image/builds))))

(deftest ^{:stratum 1} test-the-gateway-image-has-the-clojure-images-base-and-babashka
  (is (= (instructions :clojure "FROM") (instructions :gateway "FROM")))
  (is (= (filter #(str/starts-with? % "ARG BB_") (instructions :clojure "ARG"))
         (instructions :gateway "ARG")))
  (is (empty? (concat (instructions :gateway "COPY") (instructions :gateway "ADD")))
      "the context is the Dockerfile alone, so nothing is copied in")
  (is (= ["USER 1000:1000"] (instructions :gateway "USER"))))

(use-fixtures :each (fn [t]
                      (reset! gateway-image/built-ids {})
                      (reset! gateway-image/builds {})
                      (t)
                      (reset! gateway-image/built-ids {})
                      (reset! gateway-image/builds {})))
