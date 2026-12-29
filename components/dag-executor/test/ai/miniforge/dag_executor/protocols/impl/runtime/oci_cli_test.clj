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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli-test
  "Tests for OCI-CLI executor: token sanitization, URL auth, image
   management, descriptor wiring.

   Tests that need the stand-in runtime CLI are in `oci-cli-fake-runtime-test`;
   helpers both use are in `oci-cli-test-support`."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.dag-executor.protocols.executor :as proto]
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor-schema :as descriptor-schema]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli :as oci-cli]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli-test-support
    :refer [after-clean-listing basic-auth env-file-path fake-token git-config-of inspect-env-result
            private-fn recorded-clone-url recorded-remote-executor small-capture-bytes
            small-capture-drain stop-deadline-ms supported-kinds-under-test token-in?]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.acquisition :as oci-acq]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.capsule-config :as capsule-config]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.container :as oci-ctr]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.git-credentials :as oci-git]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.image :as oci-img]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :as oci-run]
   [ai.miniforge.dag-executor.protocols.impl.runtime.process :as runtime-process]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as runtime-messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.registry :as registry]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.java.shell :as shell]
   [clojure.string]
   [clojure.test :refer [deftest is testing]]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} cmd-contains?
  "True if cmd (string or arg vector) contains the substring s.
   Vector commands are joined with spaces before the check so that
   multi-word substrings like \"git fetch\" match across elements."
  [cmd s]
  (clojure.string/includes?
   (if (string? cmd) cmd (clojure.string/join " " cmd))
   s))

(def ^{:stratum 0 :private true} signal-wait-ms
  "Longest a test waits for another thread's signal before it fails."
  2000)

;; Default descriptor used by tests that exercise CLI argument shaping
;; rather than runtime selection. `make-descriptor` defaults to :docker.
(defn- ^{:stratum 0} docker-descriptor
  ([] (descriptor/make-descriptor {}))
  ([opts] (descriptor/make-descriptor opts)))

(defn- ^{:stratum 0} podman-descriptor
  "For tests describing Podman-specific behaviour (bare-hex image IDs),
   so the setup matches the runtime named in the test."
  []
  (descriptor/make-descriptor {:runtime-kind :podman}))

(defn- ^{:stratum 0} descriptor-for-kind
  [kind]
  (descriptor/make-descriptor {:runtime-kind kind}))

;; ============================================================================
;; descriptor — basic construction
;; ============================================================================
(deftest ^{:stratum 0} descriptor-defaults-to-docker-test
  (testing "make-descriptor defaults to :docker"
    (let [d (descriptor/make-descriptor {})]
      (is (= :docker (descriptor/kind d)))
      (is (= "docker" (descriptor/executable d))))))

(deftest ^{:stratum 0} descriptor-honors-explicit-executable-test
  (testing "make-descriptor uses :executable when provided"
    (let [d (descriptor/make-descriptor {:executable "/opt/homebrew/bin/docker"})]
      (is (= "/opt/homebrew/bin/docker" (descriptor/executable d))))))

(deftest ^{:stratum 0} descriptor-honors-legacy-docker-path-test
  (testing "make-descriptor falls back to :docker-path for :docker kind"
    (let [d (descriptor/make-descriptor {:docker-path "/usr/bin/docker"})]
      (is (= "/usr/bin/docker" (descriptor/executable d))))))

(deftest ^{:stratum 0} descriptor-accepts-podman-test
  (testing "make-descriptor builds a :podman descriptor in Phase 2"
    (let [d (descriptor/make-descriptor {:runtime-kind :podman})]
      (is (= :podman (descriptor/kind d)))
      (is (= "podman" (descriptor/executable d)))
      (is (descriptor/capable? d :rootless))
      (is (descriptor/capable? d :oci-images)))))

(deftest ^{:stratum 0} descriptor-rejects-nerdctl-as-unsupported-test
  (testing "make-descriptor throws :runtime/unsupported for :nerdctl (Future)"
    (try
      (descriptor/make-descriptor {:runtime-kind :nerdctl})
      (is false "expected ex-info")
      (catch clojure.lang.ExceptionInfo e
        (is (= :nerdctl (-> e ex-data :runtime/unsupported)))
        (is (contains? (-> e ex-data :runtime/supported-kinds) :docker))
        (is (contains? (-> e ex-data :runtime/supported-kinds) :podman))))))

(deftest ^{:stratum 0} descriptor-rejects-unknown-kind-test
  (testing "make-descriptor throws :runtime/unknown-kind for unknown kinds"
    (try
      (descriptor/make-descriptor {:runtime-kind :unknown-runtime})
      (is false "expected ex-info")
      (catch clojure.lang.ExceptionInfo e
        (is (= :unknown-runtime (-> e ex-data :runtime/unknown-kind)))))))

(deftest ^{:stratum 0} descriptor-validation-result-returns-anomaly-test
  (testing "constructed descriptor schema drift returns a canonical anomaly"
    (let [result (descriptor-schema/validate-descriptor-result
                  {:runtime/kind :docker})]
      (is (anomaly/anomaly? result))
      (is (= :invalid-input (:anomaly/type result)))
      (is (= :runtime/descriptor
             (get-in result [:anomaly/data :anomaly/schema]))))))

(deftest ^{:stratum 0} persist-workspace-no-changes-test
  (testing "persist-workspace! returns {:persisted? false} when no dirty files"
    (let [executor (oci-cli/create-docker-executor {:image "test:latest"})]
      (with-redefs [oci-ctr/exec-in-container
                    (fn [_descriptor _env-id cmd _opts _started]
                      (if (= cmd "git status --porcelain")
                        {:data {:exit-code 0 :stdout ""}}
                        {:data {:exit-code 0 :stdout "" :stderr ""}}))]
        (let [result (proto/persist-workspace! executor "container-1"
                                               {:branch "task/test-123"
                                                :workdir "/workspace"})]
          (is (false? (get-in result [:data :persisted?])))
          (is (true? (get-in result [:data :no-changes?]))))))))

;; ============================================================================
;; create-container --stop-timeout (N11 §2.2)
;; ============================================================================
(defn- ^{:stratum 0} capture-create-container-args
  "Run create-container with `oci-run/run-runtime-process` stubbed and return
   the captured argv. Keeps the parameterized argv tests focused on the
   assertions rather than mock plumbing. `:resources` is passed as
   create-container's resources argument; the other options are passed
   through as its keyword options."
  [descriptor & {:keys [resources] :as create-opts}]
  (let [captured-args (atom nil)
        stub          (fn [_descriptor args & _]
                        (reset! captured-args (vec args))
                        {:exit 0 :out "container-id-123\n" :err ""})
        passed-opts   (dissoc create-opts :resources)]
    (with-redefs [oci-run/run-runtime-process stub]
      (apply oci-ctr/create-container
             descriptor "test-ctr" "alpine" "/workspace" nil resources nil
             (mapcat identity passed-opts))
      @captured-args)))

(defn- ^{:stratum 0} flag-value
  [args flag]
  (second (drop-while #(not= flag %) args)))

(def ^{:stratum 0} ^:private caller-pids-limit
  "A process limit a caller passes in :resources: any value other than the
   registry default, so the test can tell which one reached argv."
  512)

(def ^{:stratum 0} ^:private time-limited-plan
  "A launch plan with a two-minute time limit and the keep-alive command
   `launch/build-launch-plan` derives from it."
  {:time-limit-ms 120000 :command ["/bin/sleep" "120"]})

;; ============================================================================
;; acquisition timeout — production-side guard against stuck Docker
;; ============================================================================
;;
;; The 2026-05-16 dogfood hung 33+ minutes when the Docker daemon stalled
;; mid acquire; PR #895 mocked the test side, this guard fails fast in
;; production. Tests target the with-acquisition-timeout helper directly so
;; they stay deterministic without a real Docker daemon.
(deftest ^{:stratum 0} with-acquisition-timeout-returns-body-result-on-success-test
  (testing "body that returns in time passes its result through unchanged"
    (let [ok-result {:ok? true :data {:environment-id "env-1"}}]
      (is (= ok-result
             (oci-acq/with-acquisition-timeout 5000 (fn [] ok-result) (constantly nil)))))))

(deftest ^{:stratum 0} with-acquisition-timeout-fires-on-deadline-test
  (testing "body that exceeds the deadline returns :timeout err"
    (let [result (oci-acq/with-acquisition-timeout
                   50
                   (fn [] (Thread/sleep 5000) :should-not-see)
                   (constantly nil))]
      (is (= false (:ok? result)))
      (is (= :timeout (:code (:error result)))
          "Uses the standard dag-executor :timeout code, not a bespoke one")
      (is (= 50 (get-in result [:error :data :timeout-ms])))
      (is (= :acquire-environment! (get-in result [:error :data :surface]))
          ":surface tags which protocol method tripped the deadline")
      (is (clojure.string/includes? (:message (:error result)) "stuck daemon")))))

(deftest ^{:stratum 0} with-acquisition-timeout-nil-or-nonpositive-disables-guard-test
  (testing "nil / 0 / negative timeout bypasses the deadline check"
    (doseq [t [nil 0 -1]]
      (is (= :body-ran
             (oci-acq/with-acquisition-timeout t (fn [] :body-ran) (constantly nil)))
          (str "timeout " (pr-str t) " must run the body without the guard")))))

(deftest ^{:stratum 0} with-acquisition-timeout-disabled-body-exception-returns-error-result-test
  (testing "disabled deadline still returns body exceptions as failure data"
    (let [result (oci-acq/with-acquisition-timeout
                   nil
                   (fn [] (throw (ex-info "boom" {:tag :disabled-timeout})))
                   (constantly nil))]
      (is (result/err? result))
      (is (= :acquire-failed (:code (:error result))))
      (is (= :disabled-timeout
             (get-in result [:error :data :exception-data :tag]))))))

(def ^{:stratum 0} ^:private body-start-wait-ms
  "How long `cancel-once-started` waits for the acquire body to start: far
   longer than a thread takes to start under load. A body not started by
   then is cancelled unrun and its test fails, rather than the cancel
   waiting forever."
  2000)

(deftest ^{:stratum 0} with-acquisition-timeout-body-exception-returns-error-result-test
  (testing "exceptions thrown by the body return failure data instead of throwing"
    (let [result (oci-acq/with-acquisition-timeout
                   5000
                   (fn [] (throw (ex-info "boom" {:tag :original})))
                   (constantly nil))]
      (is (false? (:ok? result)))
      (is (= :acquire-failed (:code (:error result))))
      (is (= "boom" (:message (:error result))))
      (is (= :acquire-environment! (get-in result [:error :data :surface])))
      (is (= "clojure.lang.ExceptionInfo"
             (get-in result [:error :data :exception-class])))
      (is (= {:tag :original}
             (get-in result [:error :data :exception-data]))))))

(deftest ^{:stratum 0} with-acquisition-timeout-never-runs-a-body-cancelled-before-it-starts-test
  (testing "given a deadline that fires before any thread starts the body →
            the caller gets the timeout and the task is cancelled, so a
            thread that then runs it never runs the body, and abandon! is
            not called"
    ;; An unsubmitted task is a body no thread has started yet.
    (let [ran         (promise)
          abandoned   (promise)
          task        (atom nil)
          deadline-ms 50
          r           (with-redefs [future-call (fn [f] (reset! task (java.util.concurrent.FutureTask. ^Callable f)))]
                        (oci-acq/with-acquisition-timeout
                          deadline-ms
                          #(deliver ran true)
                          #(deliver abandoned %)))
          ^java.util.concurrent.FutureTask unstarted @task]
      (.run unstarted)
      (is (= :timeout (get-in r [:error :code])))
      (is (.isCancelled unstarted))
      (is (not (realized? ran)))
      (is (not (realized? abandoned))))))

(deftest ^{:stratum 0} without-interrupt-returns-or-throws-what-f-did-test
  (testing "the value (f) returns, or the exception it threw, unwrapped; (f)
            does not see this thread's pending interrupt, which is set again
            after"
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"boom"
                          (oci-acq/without-interrupt #(throw (ex-info "boom" {})))))
    (.interrupt (Thread/currentThread))
    ;; Read before `is`, which clears a pending interrupt.
    (let [seen (oci-acq/without-interrupt #(.isInterrupted (Thread/currentThread)))
          flag (Thread/interrupted)]
      (is (false? seen))
      (is (true? flag)))))

(deftest ^{:stratum 0} with-acquisition-timeout-cleanup-survives-a-late-cancel-test
  (testing "a body that returns between the abandonment and the cancelling
            interrupt has abandon! running when the interrupt lands, and
            abandon! still finishes: the interrupt does not reach it"
    (let [go         (promise)
          in-cleanup (promise)
          finished   (promise)
          cancel     future-cancel]
      ;; Abandoned, not yet cancelled: let the body return and abandon!
      ;; begin, then deliver the interrupt.
      (with-redefs [future-cancel (fn [f]
                                    (deliver go true)
                                    (deref in-cleanup 2000 nil)
                                    (cancel f))]
        (let [r (oci-acq/with-acquisition-timeout
                  50
                  (fn [] @go {:ok? true :data {:environment-id "late"}})
                  (fn [_]
                    (deliver in-cleanup true)
                    (deliver finished (try (Thread/sleep 300)
                                           :finished
                                           (catch InterruptedException _ :interrupted)))))]
          (is (= :timeout (get-in r [:error :code])))
          (is (= :finished (deref finished 2000 :not-finished))))))))

(deftest ^{:stratum 0} run-runtime-interrupt-destroys-child-process-test
  (testing "interrupting a runtime call does not wait for the child command to finish"
    (let [descriptor {:runtime/executable "/bin/sleep"}
          started? (promise)
          worker (Thread.
                  (fn []
                    (deliver started? true)
                    (oci-run/run-runtime descriptor "5")))]
      (.start worker)
      (is (= true (deref started? 1000 false)))
      (.interrupt worker)
      ;; Join with 4s — comfortably under the 5s child sleep, so a dead worker
      ;; still proves the interrupt short-circuited the sleep, but with enough
      ;; headroom that thread-teardown scheduling under a saturated full-suite
      ;; run doesn't flake (1500ms raced under `poly test :all` load).
      (.join worker 4000)
      (is (false? (.isAlive worker))
          "interrupt must destroy the child and end the worker well before the 5s sleep"))))

(deftest ^{:stratum 0} run-runtime-returns-interrupted-result-test
  (testing "run-runtime reports interruption as process result data"
    (let [descriptor {:runtime/executable "/bin/sleep"}
          started? (promise)
          runtime-result (promise)
          worker (Thread.
                  (fn []
                    (deliver started? true)
                    (deliver runtime-result
                             (oci-run/run-runtime descriptor "5"))))]
      (.start worker)
      (is (= true (deref started? 1000 false)))
      (.interrupt worker)
      (let [result (deref runtime-result 4000 :timeout)]
        (is (not= :timeout result))
        (is (= 130 (:exit result)))
        (is (clojure.string/includes? (:err result) "interrupted"))))))

(defn- ^{:stratum 0} credentialed-calls
  "The [cmd opts] in `calls` that carried an env."
  [calls]
  (filter (fn [[_ opts]] (:env opts)) calls))

(deftest ^{:stratum 0} exec-never-passes-a-refused-env-name-test
  (testing "an exec env name the launch gate refuses (DOCKER_CUSTOM_HEADERS
            or *) never reaches the runtime argv or the CLI's environment"
    (let [calls (atom [])]
      (with-redefs [oci-run/run-runtime-process-timed
                    (fn [_ms _d args & {:as opts}]
                      (swap! calls conj [args (:env opts)])
                      {:exit 0 :out "" :err "" :out-bytes (byte-array 0) :err-bytes (byte-array 0)})]
        (doseq [n ["DOCKER_CUSTOM_HEADERS" "*"]]
          (proto/execute! (oci-cli/create-docker-executor {:image "test:latest"}) "c1" ["true"]
                          {:env {n "Authorization=Bearer x"}}))
        (doseq [[args env] @calls]
          (is (not-any? #(or (= "*" %) (clojure.string/includes? % "Bearer x")) args))
          (is (not-any? #{"DOCKER_CUSTOM_HEADERS" "*"} (keys env))))))))

;; ============================================================================
;; sanitize-token
;; ============================================================================
(deftest ^{:stratum 0} sanitize-token-github-test
  (testing "sanitizes GitHub x-access-token"
    (let [sanitize (private-fn 'sanitize-token)]
      (is (= "https://x-access-token:***@github.com/o/r.git"
             (sanitize "https://x-access-token:ghp_abc123@github.com/o/r.git"))))))

(deftest ^{:stratum 0} sanitize-token-gitlab-test
  (testing "sanitizes GitLab oauth2 token"
    (let [sanitize (private-fn 'sanitize-token)]
      (is (= "https://oauth2:***@gitlab.com/g/p.git"
             (sanitize "https://oauth2:glpat-xyz@gitlab.com/g/p.git"))))))

(deftest ^{:stratum 0} sanitize-token-no-token-test
  (testing "passes through strings without tokens"
    (let [sanitize (private-fn 'sanitize-token)]
      (is (= "git clone https://github.com/o/r.git"
             (sanitize "git clone https://github.com/o/r.git"))))))

;; ============================================================================
;; git-credential-env — per-command git auth (N11 §2.2)
;; ============================================================================
(deftest ^{:stratum 0} git-credential-env-test
  (let [cred-env (private-fn 'git-credential-env)
        auth     {:user "x-access-token" :token "tok"}]
    (testing "an Authorization header scoped to the remote's host, with no
              hooks, credential helper, askpass or non-https transport"
      (let [env (cred-env "https://github.com/o/r.git" auth)]
        (is (= {"core.hooksPath"       "/dev/null"
                "credential.helper"    ""
                "protocol.allow"       "never"
                "protocol.https.allow" "always"
                "http.https://github.com/.extraheader"
                (str "Authorization: Basic " (basic-auth "x-access-token" "tok"))}
               (git-config-of env)))
        (is (= [["http.https://github.com/.extraheader" ""]
                ["http.https://github.com/.extraheader"
                 (str "Authorization: Basic " (basic-auth "x-access-token" "tok"))]]
               (take-last 2 ((private-fn 'git-config-entries) env)))
            "an empty extraheader first drops any header image or workspace config set")
        (is (= "0" (get env "GIT_TERMINAL_PROMPT")))
        (is (= "" (get env "GIT_ASKPASS")))))
    (testing "a repository served at the host root is authenticated too"
      (is (= (str "Authorization: Basic " (basic-auth "x-access-token" "tok"))
             (get (git-config-of (cred-env "https://git.example.com" auth))
                  "http.https://git.example.com/.extraheader"))))
    (testing "an http remote gets its header too, and the http transport"
      (is (some #{(str "Authorization: Basic " (basic-auth "x-access-token" "tok"))}
                (vals (cred-env "http://git.example.com/r.git" auth))))
      (is (= "always" (get (git-config-of (cred-env "http://git.example.com/r.git" auth))
                           "protocol.http.allow"))))
    (testing "no token, or a URL that is not http(s), yields no credential"
      (is (= {} (cred-env "https://github.com/o/r.git" nil)))
      (is (= {} (cred-env "git@github.com:o/r.git" auth))))))

(deftest ^{:stratum 0} git-remote-test
  (let [git-remote (private-fn 'git-remote)]
    (testing "an explicit nil :host-kind is inferred, like an absent one"
      (is (= :github (:host-kind (git-remote {:repo-url "https://github.com/o/r.git"
                                              :host-kind nil})))))
    (testing "userinfo is stripped from both URLs and kept as the credential"
      (is (= {:repo-url  "https://github.com/o/r.git"
              :https-url "https://github.com/o/r.git"
              :host-kind :github
              :url-auth  {:user "bob" :token "s3cr%t"}}
             (git-remote {:repo-url "https://bob:s3cr%25t@github.com/o/r.git"}))))
    (testing "a username alone is stripped and carries no credential"
      (is (= "https://github.com/o/r.git"
             (:https-url (git-remote {:repo-url "https://bob@github.com/o/r.git"}))))
      (is (nil? (:url-auth (git-remote {:repo-url "https://bob@github.com/o/r.git"})))))
    (testing "a mixed-case scheme is lowercased, with or without userinfo,
              so the credential env still matches the URL"
      (doseq [[given url auth k]
              [["HTTPS://bob:pw@git.example.com/r.git" "https://git.example.com/r.git"
                {:user "bob" :token "pw"} "http.https://git.example.com/.extraheader"]
               ["Http://bob:pw@git.example.com/r.git" "http://git.example.com/r.git"
                {:user "bob" :token "pw"} "http.http://git.example.com/.extraheader"]
               ["HTTPS://git.example.com/r.git" "https://git.example.com/r.git"
                nil "http.https://git.example.com/.extraheader"]]]
        (let [remote (git-remote {:repo-url given})]
          (is (= url (:repo-url remote) (:https-url remote)))
          (is (= auth (:url-auth remote)))
          (is (contains? (git-config-of ((private-fn 'git-credential-env) (:https-url remote)
                                                                          {:user "u" :token "t"}))
                         k)))))))

(deftest ^{:stratum 0} git-remote-infers-the-provider-from-the-host-alone-test
  (testing "a provider's host, in any case, port or URL form, names that
            provider; a host or path that only contains its name is
            :generic, so no GitHub or GitLab token is resolved for it; an
            explicit :host-kind still wins"
    (let [host-kind #(:host-kind ((private-fn 'git-remote) {:repo-url %}))]
      (doseq [url ["https://github.com/o/r.git" "HTTPS://GitHub.COM/o/r.git"
                   "https://bob:pw@github.com:443/o/r.git" "git@github.com:o/r.git"
                   "ssh://git@github.com/o/r.git"]]
        (is (= :github (host-kind url)) url))
      (is (= :gitlab (host-kind "https://gitlab.com/g/r.git")))
      (doseq [url ["https://github.com.attacker.example/o/r.git"
                   "https://attacker.example/github.com/r.git"
                   "https://attacker.example/r.git?x=github.com"
                   "git@attacker.example:github.com/r.git"
                   "https://bob:github.com@attacker.example/r.git"
                   "https://gitlab.attacker.example/g/r.git"
                   "/srv/github.com/r.git"]]
        (is (= :generic (host-kind url)) url))
      (is (= :gitlab (:host-kind ((private-fn 'git-remote)
                                  {:repo-url "https://git.example.com/g/r.git" :host-kind :gitlab})))))))

(deftest ^{:stratum 0} test-a-remote-credential-is-a-string-token-for-its-host-or-none
  (let [git-auth (private-fn 'git-auth)]
    (with-redefs [oci-git/resolve-git-token (fn [_url _opts] "tok")]
      (testing "given a resolved token → oauth2 as the user for GitLab, x-access-token for the others"
        (is (= {:user "oauth2" :token "tok"} (git-auth {:host-kind :gitlab})))
        (is (= {:user "x-access-token" :token "tok"} (git-auth {:host-kind :github}))))
      (testing "given a credential in the URL → it wins over the resolved token"
        (is (= {:user "bob" :token "pw"}
               (git-auth {:host-kind :github :url-auth {:user "bob" :token "pw"}})))))
    (with-redefs [oci-git/resolve-git-token (fn [_url _opts] "tok")]
      (testing "given a plain http remote → no credential, so the token is not sent"
        (is (nil? (git-auth {:host-kind :generic :https-url "http://git.example.com/r.git"})))))
    (with-redefs [oci-git/resolve-git-token (fn [_url _opts] nil)]
      (testing "given no token → no credential"
        (is (nil? (git-auth {:host-kind :github})))))
    (testing "given a resolved token that is a number or an anomaly →
              :git-token-invalid, naming the host kind and never the value"
      (let [refused (anomaly/anomaly :invalid-input "profile.edn: :tokens :github must be a non-blank string" {})]
        (doseq [token [4242 refused]]
          (with-redefs [oci-git/resolve-git-token (fn [_url _opts] token)]
            (let [r (git-auth {:host-kind :github})]
              (is (= :git-token-invalid (get-in r [:error :code])))
              (is (= (runtime-messages/t :oci/git-token-invalid {:host-kind :github})
                     (get-in r [:error :message])))
              (is (not (clojure.string/includes? (pr-str r) "4242")))
              (is (= (when (anomaly/anomaly? token) token) (get-in r [:error :data :anomaly]))))))))
    (testing "given a credential whose token is not a string → no credential env"
      (is (= {} ((private-fn 'git-credential-env) "https://github.com/o/r.git"
                                                  {:user "x-access-token" :token 4242}))))))

;; ============================================================================
;; executor-type reflects descriptor kind
;; ============================================================================
(deftest ^{:stratum 0} executor-type-from-descriptor-test
  (testing "OciCliExecutor reports its descriptor's runtime kind"
    (doseq [kind supported-kinds-under-test]
      (testing (str "kind " kind)
        (let [exec (oci-cli/create-oci-cli-executor
                    {:runtime-kind kind :image "test:latest"})]
          (is (= kind (proto/executor-type exec))))))))

(def ^{:stratum 0} ^:private endless-writer
  "A runtime executable that writes to stdout until it is stopped."
  {:runtime/executable "/usr/bin/yes"})

;; ============================================================================
;; run-runtime-timed / run-runtime-process-timed — per-subprocess deadline
;; ============================================================================
;;
;; Covers the 2026-07-18 fix: `execute!`, `release-environment!`, `copy-to!`,
;; and `copy-from!` now route through bounded waitFor rather than parking
;; the JVM thread indefinitely if Docker stalls (2026-05-16 dogfood follow-up).
(deftest ^{:stratum 0} run-runtime-timed-fires-on-deadline-test
  (testing "returns exit 124 when the subprocess exceeds the per-op timeout"
    (let [run-timed  (private-fn 'run-runtime-timed)
          descriptor {:runtime/executable "/bin/sleep"}
          result     (run-timed 100 descriptor "10")]
      (is (= 124 (:exit result))
          "exit 124 mirrors the GNU timeout(1) convention for a killed-by-timeout command")
      (is (clojure.string/includes? (:err result) "100")
          "error message includes the timeout-ms so operators can distinguish from a real failure"))))

(deftest ^{:stratum 0} run-runtime-process-timed-fires-on-deadline-test
  (testing "returns exit 124 with empty byte arrays when the subprocess exceeds the timeout"
    (let [run-timed  (private-fn 'run-runtime-process-timed)
          descriptor {:runtime/executable "/bin/sleep"}
          result     (run-timed 100 descriptor ["10"])]
      (is (= 124 (:exit result)))
      (is (= "" (:out result)))
      (is (clojure.string/includes? (:err result) "100"))
      (is (zero? (alength ^bytes (:out-bytes result))))
      (is (zero? (alength ^bytes (:err-bytes result)))))))

(deftest ^{:stratum 0} run-runtime-timed-nil-timeout-is-unbounded-test
  (testing "nil timeout-ms disables the deadline (backward-compatible with run-runtime)"
    (let [run-timed  (private-fn 'run-runtime-timed)
          descriptor {:runtime/executable "/bin/echo"}
          result     (run-timed nil descriptor "hello")]
      (is (= 0 (:exit result)))
      (is (clojure.string/includes? (:out result) "hello")))))

(deftest ^{:stratum 0} execute-git-credentials-test
  (testing ":git-credentials? adds the recorded remote's credential to the
            caller's env; without it the command gets only the caller's env"
    (let [seen (atom [])]
      (with-redefs [oci-git/resolve-git-token (fn [_url _opts] fake-token)
                    oci-ctr/container-git-count  (fn [_ _ _] 0)
                    oci-ctr/exec-in-container (after-clean-listing
                                               (fn [_d _id _cmd opts _started] (swap! seen conj opts)
                                                 (result/ok {:exit-code 0})))]
        (let [executor (recorded-remote-executor)]
          (proto/execute! executor "c1" ["git" "push"] {:git-credentials? true
                                                        :env {"GH_TOKEN" "t"}})
          (proto/execute! executor "c1" ["git" "push"] {:env {"GH_TOKEN" "t"}}))
        (let [[with-creds without] @seen]
          (is (= "t" (get-in with-creds [:env "GH_TOKEN"])))
          (is (contains? (git-config-of (:env with-creds)) "http.https://github.com/.extraheader"))
          (is (= {"GH_TOKEN" "t"} (:env without))))))))

(deftest ^{:stratum 0} test-a-callers-git-config-follows-the-credential-and-precedes-the-locks
  (testing "given a caller's own GIT_CONFIG_* block (release's push retry) → kept, numbered
            after the recorded remote's so it wins over them, and before the locks, which win last"
    (let [seen (atom nil)]
      (with-redefs [oci-git/resolve-git-token (fn [_url _opts] fake-token)
                    oci-ctr/container-git-count  (fn [_ _ _] 0)
                    oci-ctr/exec-in-container (after-clean-listing
                                               (fn [_d _id _cmd opts _started] (reset! seen opts)
                                                 (result/ok {:exit-code 0})))]
        (proto/execute! (recorded-remote-executor) "c1" ["git" "push"]
                        {:git-credentials? true
                         :env {"GH_TOKEN"           "t"
                               "GIT_CONFIG_COUNT"   "1"
                               "GIT_CONFIG_KEY_0"   "url.https://github.com/.insteadOf"
                               "GIT_CONFIG_VALUE_0" "git@github.com:"}})
        (let [entries ((private-fn 'git-config-entries) (:env @seen))
              at      #(.indexOf ^java.util.List (vec entries) %)
              last-at #(.lastIndexOf ^java.util.List (vec entries) %)
              caller  ["url.https://github.com/.insteadOf" "git@github.com:"]]
          (is (< (at ["core.hooksPath" "/dev/null"]) (at caller) (last-at ["protocol.allow" "never"])))
          (is (= ["protocol.https.allow" "always"] (last entries)))
          (is (= "t" (get-in @seen [:env "GH_TOKEN"]))))))))

(deftest ^{:stratum 0} execute-turns-git-tracing-off-for-a-callers-header-test
  (testing "with no credential resolved, a caller's own Authorization header
            (release's push retry) still runs with git tracing off, over a
            GIT_TRACE_CURL and GIT_TRACE_REDACT=0 the container inherits"
    (let [seen   (atom [])
          header "Authorization: Basic eC1hY2Nlc3MtdG9rZW46dA=="
          env    {"GH_TOKEN"           "t"
                  "GIT_CONFIG_COUNT"   "1"
                  "GIT_CONFIG_KEY_0"   "http.https://github.com/.extraHeader"
                  "GIT_CONFIG_VALUE_0" header}]
      (with-redefs [oci-git/resolve-git-token (fn [_url _opts] nil)
                    oci-ctr/container-git-count (fn [_ _ _] 0)
                    oci-ctr/exec-in-container (after-clean-listing
                                               (fn [_d _id _cmd opts _started] (swap! seen conj opts)
                                                 (result/ok {:exit-code 0})))]
        (let [executor (recorded-remote-executor)]
          (proto/execute! executor "c1" ["git" "push"] {:git-credentials? true :env env})
          (proto/execute! executor "c1" ["git" "push"] {:env env})))
      (is (= 2 (count @seen)))
      (doseq [{e :env} @seen]
        (is (= header (get e "GIT_CONFIG_VALUE_0")))
        (is (= "1" (get e "GIT_TRACE_REDACT")))
        (is (= ["0" "0"] (map #(get e %) ["GIT_TRACE_CURL" "GIT_TRACE2_EVENT"])))))))

(deftest ^{:stratum 0} credential-env-forces-git-trace-redaction-test
  (testing "a credentialed git command runs with header redaction forced on
            and git's trace targets off, so a GIT_TRACE_CURL file and
            GIT_TRACE_REDACT=0 inherited from the container cannot record
            the Authorization header"
    (let [seen (atom nil)]
      (with-redefs [oci-git/resolve-git-token    (fn [_url _opts] fake-token)
                    oci-ctr/container-git-count  (fn [_ _ _] 0)
                    oci-ctr/exec-in-container    (after-clean-listing
                                                  (fn [_d _id _cmd opts _started] (reset! seen opts)
                                                    (result/ok {:exit-code 0})))]
        (proto/execute! (recorded-remote-executor) "c1" ["git" "push"] {:git-credentials? true})
        (is (= "1" (get-in @seen [:env "GIT_TRACE_REDACT"])))
        (is (= ["0" "0" "0"] (map #(get-in @seen [:env %]) ["GIT_TRACE" "GIT_TRACE_CURL" "GIT_TRACE2_EVENT"])))
        (is (not (contains? (:env @seen) "GIT_CURL_VERBOSE")))))))

(deftest ^{:stratum 0} credentialed-exec-overrides-keyword-keyed-trace-settings-test
  (testing "a caller's trace settings named by keyword are read by string
            name, so git-trace-off-env replaces them and the command gets one
            spelling of each, not the caller's GIT_TRACE_CURL file and
            GIT_TRACE_REDACT=0 beside the forced ones"
    (let [seen (atom nil)]
      (with-redefs [oci-git/resolve-git-token    (fn [_url _opts] fake-token)
                    oci-ctr/container-git-count  (fn [_ _ _] 0)
                    oci-ctr/exec-in-container    (after-clean-listing
                                                  (fn [_d _id _cmd opts _started] (reset! seen opts)
                                                    (result/ok {:exit-code 0})))]
        (proto/execute! (recorded-remote-executor) "c1" ["git" "push"]
                        {:git-credentials? true
                         :env {:GIT_TRACE_CURL "/tmp/trace" :GIT_TRACE_REDACT "0"}})
        (is (every? string? (keys (:env @seen))))
        (is (= "0" (get-in @seen [:env "GIT_TRACE_CURL"])))
        (is (= "1" (get-in @seen [:env "GIT_TRACE_REDACT"])))))))

(deftest ^{:stratum 0} test-a-numeric-git-config-count-is-read-as-its-text
  (testing "given a caller's GIT_CONFIG_COUNT as a number, which the env file writes as its
            text → with and without :git-credentials? the command runs with the caller's
            header first and git tracing off; without, the count is \"1\""
    (let [seen   (atom [])
          header "Authorization: Basic eC1hY2Nlc3MtdG9rZW46dA=="
          env    {"GIT_CONFIG_COUNT"   1
                  "GIT_CONFIG_KEY_0"   "http.https://github.com/.extraHeader"
                  "GIT_CONFIG_VALUE_0" header}]
      (with-redefs [oci-git/resolve-git-token (fn [_url _opts] nil)
                    oci-ctr/container-git-count (fn [_ _ _] 0)
                    oci-ctr/exec-in-container (after-clean-listing
                                               (fn [_d _id _cmd opts _started] (swap! seen conj opts)
                                                 (result/ok {:exit-code 0})))]
        (let [executor (recorded-remote-executor)]
          (doseq [opts [{:git-credentials? true :env env} {:env env}]]
            (is (result/ok? (proto/execute! executor "c1" ["git" "push"] opts))))))
      (is (= 2 (count @seen)))
      (doseq [{e :env} @seen]
        (is (= ["http.https://github.com/.extraHeader" header] (first ((private-fn 'git-config-entries) e))))
        (is (= "0" (get e "GIT_TRACE2_EVENT"))))
      (is (= "1" (get-in (second @seen) [:env "GIT_CONFIG_COUNT"]))))))

(deftest ^{:stratum 0} test-the-credential-env-follows-the-containers-git-config
  (testing "given a container env with its own GIT_CONFIG_* tuple (an image's http.proxy) →
            the credential's entries are numbered after it, so the exec's GIT_CONFIG_COUNT
            keeps it rather than replacing it, and that tuple is not sent again"
    (let [seen (atom nil)]
      (with-redefs [oci-git/resolve-git-token (fn [_url _opts] fake-token)
                    oci-run/run-runtime-timed (fn [_ms _d & args]
                                                (when (= "inspect" (first args))
                                                  (inspect-env-result "PATH=/bin" "GIT_CONFIG_COUNT=1"
                                                                      "GIT_CONFIG_KEY_0=http.proxy"
                                                                      "GIT_CONFIG_VALUE_0=http://proxy:3128")))
                    oci-ctr/exec-in-container (after-clean-listing
                                               (fn [_d _id _cmd opts _started] (reset! seen opts)
                                                 (result/ok {:exit-code 0})))]
        (proto/execute! (recorded-remote-executor) "c1" ["git" "push"] {:git-credentials? true})
        (let [env (:env @seen)]
          (is (not (contains? env "GIT_CONFIG_KEY_0"))
              "the container's own entry stays in its env, not sent again")
          (is (= "core.hooksPath" (get env "GIT_CONFIG_KEY_1")))
          (is (some #{(str "Authorization: Basic " (basic-auth "x-access-token" fake-token))}
                    (map second ((private-fn 'git-config-entries) env))))
          (is (= "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin" (get env "PATH"))
              "the rules' PATH, not the container's"))))))

(deftest ^{:stratum 0} persist-without-push-resolves-no-token-test
  (testing "a persist that reaches no remote (:push? false, nothing to
            commit) never resolves the credential, so a slow token lookup
            (gh auth token) cannot hold it up. With :push? true the
            ls-remote that checks for a held commit needs the credential."
    (let [lookups (atom 0)]
      (with-redefs [oci-git/resolve-git-token (fn [_url _opts] (swap! lookups inc) fake-token)
                    oci-ctr/exec-in-container (fn [_d _id _cmd _opts _started]
                                                {:data {:exit-code 0 :stdout ""}})]
        (is (true? (get-in (proto/persist-workspace! (recorded-remote-executor) "c1"
                                                     {:branch "task/x" :push? false})
                           [:data :no-changes?])))
        (is (zero? @lookups))))))

(deftest ^{:stratum 0} git-credential-env-is-read-by-git-test
  (testing "git takes the credential config from the env over the
            workspace's own .git/config, and the config file never holds it"
    (let [dir (.toFile (java.nio.file.Files/createTempDirectory
                        "cred-env" (make-array java.nio.file.attribute.FileAttribute 0)))
          env ((private-fn 'git-credential-env) "https://github.com/o/r.git"
                                                {:user "x-access-token" :token fake-token})
          git (fn [& args]
                (apply shell/sh "git" "-C" (str dir)
                       (concat args [:env (merge (into {} (System/getenv)) env)])))
          get-config #(clojure.string/trim (:out (git "config" "--get" %)))]
      (try
        (git "init" "-q")
        (git "config" "--local" "core.hooksPath" "/workspace/.evil-hooks")
        (git "config" "--local" "credential.helper" "/workspace/evil-helper")
        (is (= (get (git-config-of env) "http.https://github.com/.extraheader")
               (get-config "http.https://github.com/.extraheader")))
        (is (= "/dev/null" (get-config "core.hooksPath")))
        (is (= "" (get-config "credential.helper")))
        (is (not (token-in? (slurp (java.io.File. dir ".git/config")))))
        (finally
          (run! #(.delete ^java.io.File %) (reverse (file-seq dir))))))))

(deftest ^{:stratum 0} git-trace-off-env-overrides-a-configured-trace2-target-test
  (testing "trace2 targets set in global git config, with trace2.envVars
            naming the credential's GIT_CONFIG_VALUE_n, record the
            Authorization header unless git-trace-off-env turns them off;
            git reads an empty GIT_TRACE2* as unset and uses the config"
    (let [home    (.toFile (java.nio.file.Files/createTempDirectory
                            "trace2-home" (make-array java.nio.file.attribute.FileAttribute 0)))
          kinds   ["normal" "event" "perf"]
          targets (mapv #(java.io.File. home ^String %) kinds)
          cred    ((private-fn 'git-credential-env) "https://github.com/o/r.git"
                                                    {:user "x-access-token" :token fake-token})
          ;; No inherited GIT_* (a hook's GIT_CONFIG_GLOBAL), so HOME's
          ;; .gitconfig is the only config git reads.
          host    (into {} (remove #(clojure.string/starts-with? (key %) "GIT_")) (System/getenv))
          git     (fn [env]
                    (shell/sh "git" "version"
                              :env (merge host
                                          {"HOME" (str home) "XDG_CONFIG_HOME" (str home)
                                           "GIT_CONFIG_NOSYSTEM" "1"}
                                          cred env)))]
      (try
        (spit (java.io.File. home ".gitconfig")
              (str "[trace2]\n"
                   (apply str (map #(str "\t" %1 "Target = " %2 "\n") kinds targets))
                   "\tenvVars = "
                   (clojure.string/join "," (filter #(clojure.string/starts-with? % "GIT_CONFIG_VALUE_")
                                                    (keys cred)))
                   "\n"))
        (git {})
        (is (every? #(and (.exists ^java.io.File %) (token-in? (slurp %))) targets)
            "control: with no trace env, each configured target records the header")
        (run! #(.delete ^java.io.File %) targets)
        (git oci-git/git-trace-off-env)
        (is (not-any? #(.exists ^java.io.File %) targets))
        (finally
          (run! #(.delete ^java.io.File %) (reverse (file-seq home))))))))

(deftest ^{:stratum 0} write-env-file-deletes-the-file-when-the-write-fails-test
  (testing "a write that fails after the temp file exists (a full /tmp)
            deletes it before the error propagates, so no partial
            credential file stays on disk"
    (let [written (atom nil)]
      (with-redefs [spit (fn [f _content]
                           (reset! written f)
                           (throw (java.io.IOException. "No space left on device")))]
        (is (thrown-with-msg? java.io.IOException #"No space left"
                              ((private-fn 'write-env-file!) [["GH_TOKEN" "t"]]))))
      (is (instance? java.io.File @written))
      (is (not (.exists ^java.io.File @written))))))

(deftest ^{:stratum 0} with-git-credentials-reads-keyword-keyed-env-test
  (testing "a caller's env named by keyword, which plain exec accepts, is read
            by string name: with :git-credentials? its GIT_CONFIG_* entries are
            kept and numbered after the credential's; without it they still get
            git tracing off, and no variable reaches the command under both a
            keyword and a string name"
    (let [with-git-credentials (private-fn 'with-git-credentials)
          caller-env           {:GIT_CONFIG_COUNT   "1"
                                :GIT_CONFIG_KEY_0   "http.proxy"
                                :GIT_CONFIG_VALUE_0 "http://proxy.example:3128"
                                :GIT_TRACE          "1"
                                :HOME               "/capsule-home"}
          cred                 (delay {"GIT_CONFIG_COUNT" "1"
                                       "GIT_CONFIG_KEY_0" "core.hooksPath"
                                       "GIT_CONFIG_VALUE_0" "/dev/null"})
          credentialed         (:env (with-git-credentials {:git-credentials? true :env caller-env} cred (delay 0)))
          plain                (:env (with-git-credentials {:env caller-env} cred (delay 0)))]
      (is (= [["core.hooksPath" "/dev/null"] ["http.proxy" "http://proxy.example:3128"]]
             ((private-fn 'git-config-entries) credentialed)))
      (doseq [env [credentialed plain]]
        (is (every? string? (keys env)))
        (is (= "0" (get env "GIT_TRACE")))
        (is (= "1" (get env "GIT_TRACE_REDACT")))
        (is (= "/capsule-home" (get env "HOME"))))
      (is (= [["http.proxy" "http://proxy.example:3128"]]
             ((private-fn 'git-config-entries) plain))))))

(deftest ^{:stratum 0} test-a-callers-keyword-keyed-git-config-reaches-a-credentialed-command
  (testing "given :git-credentials? and no credential resolved → a caller's keyword-keyed
            GIT_CONFIG_* entries still reach the command, first"
    (let [seen (atom nil)]
      (with-redefs [oci-git/resolve-git-token (fn [_url _opts] nil)
                    oci-ctr/container-git-count (fn [_ _ _] 0)
                    oci-ctr/exec-in-container (after-clean-listing
                                               (fn [_d _id _cmd opts _started] (reset! seen opts)
                                                 (result/ok {:exit-code 0})))]
        (proto/execute! (recorded-remote-executor) "c1" ["git" "push"]
                        {:git-credentials? true
                         :env {:GIT_CONFIG_COUNT   "1"
                               :GIT_CONFIG_KEY_0   "url.https://github.com/.insteadOf"
                               :GIT_CONFIG_VALUE_0 "git@github.com:"}})
        (is (= ["url.https://github.com/.insteadOf" "git@github.com:"]
               (first ((private-fn 'git-config-entries) (:env @seen)))))))))

(deftest ^{:stratum 0} persist-and-restore-use-the-clone-url-without-a-credential-test
  (testing "with no HTTP credential, persist and restore go to the URL bootstrap
            cloned: an SSH clone stays on SSH, and a repository cloned over
            HTTPS (with a token since gone) stays on HTTPS, anonymously"
    (doseq [[clone-url expected unexpected]
            [["git@github.com:o/r.git" "git@github.com:o/r.git" "https://github.com/o/r.git"]
             ["https://github.com/o/r.git" "https://github.com/o/r.git" "git@github.com:o/r.git"]]]
      (let [executor (recorded-remote-executor {:repo-url "git@github.com:o/r.git" :clone-url clone-url})
            calls    (atom [])]
        (with-redefs [oci-git/resolve-git-token (fn [_url _opts] nil)
                      oci-ctr/exec-in-container
                      (fn [_d _id cmd opts _started]
                        (swap! calls conj [cmd opts])
                        (result/ok {:exit-code 0
                                    :stdout (if (= cmd "git status --porcelain") " M f" "sha")}))]
          (is (true? (get-in (proto/persist-workspace! executor "c1" {:branch "task/x"})
                             [:data :persisted?])))
          (is (true? (get-in (proto/restore-workspace! executor "c1" {:branch "task/x"})
                             [:data :restored?])))
          (let [network (filter (fn [[cmd _]] (and (vector? cmd) (some #{"push" "fetch" "ls-remote"} cmd)))
                                @calls)]
            (is (seq network) clone-url)
            (is (every? (fn [[cmd _]] (some #{expected} cmd)) network) clone-url)
            (is (not-any? (fn [[cmd _]] (some #{unexpected} cmd)) network) clone-url)
            (is (not-any? (fn [[_ opts]] (seq (:env opts))) network) clone-url)))))))

(def ^{:stratum 0} ^:private non-string-token 4242)

(def ^{:stratum 0} ^:private disallowed-key
  "A workspace config key outside the allowlist, which the capsule can set."
  "core.pager")

(def ^{:stratum 0} ^:private planted-pager
  "The value planted under `disallowed-key`. No refusal may hold it."
  "planted-pager-4242")

(defn- ^{:stratum 0} listing-call
  "Runs CALL (a fn of the executor) with a token, on an executor with a
   recorded remote whose workspace config listing answers LISTED, an
   execute! result, and whose `git --version` answers VERSIONED, git
   2.43.0 when not given. Every other command exits 0 with a changed
   file. Returns the result and every command the container was asked to
   run."
  ([listed call] (listing-call (result/ok {:exit-code 0 :stdout "git version 2.43.0\n"}) listed call))
  ([versioned listed call]
   (let [calls (atom [])]
     (with-redefs [oci-git/resolve-git-token (fn [_url _opts] fake-token)
                   oci-ctr/container-git-count (fn [_ _ _] 0)
                   oci-ctr/exec-in-container (fn [_d _id cmd _opts _started]
                                               (swap! calls conj cmd)
                                               (condp = cmd
                                                 capsule-config/version-argv
                                                 versioned
                                                 capsule-config/listing-argv
                                                 listed
                                                 (result/ok {:exit-code 0 :stdout " M f"})))]
       [(call (recorded-remote-executor)) @calls]))))

(def ^{:stratum 0} ^:private stopped-version-reads
  "`git --version`'s execute! result when the call's deadline stopped it,
   and when an interrupt did, as [label versioned version-read-key
   listing-key]."
  [["timed out" (assoc (result/ok {:exit-code runtime-process/timeout-exit-code :stdout "" :stderr ""})
                       :timed-out? true)
    :oci/git-version-read-timed-out :oci/workspace-config-listing-timed-out]
   ["interrupted" (result/ok {:exit-code runtime-process/interrupted-exit-code :stdout "" :stderr ""})
    :oci/git-version-read-interrupted :oci/workspace-config-listing-interrupted]])

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} refused-token-call
  "Runs CALL (a fn of the executor) on an executor with a recorded remote
   whose token resolves to `non-string-token`. Returns the result and every
   command the container was asked to run or inspect."
  [call]
  (let [calls (atom [])]
    (with-redefs [oci-git/resolve-git-token (fn [_url _opts] non-string-token)
                  oci-ctr/container-git-count (fn [_d id _until] (swap! calls conj [:inspect id]) 0)
                  oci-ctr/exec-in-container (fn [_d _id cmd _opts _started]
                                              (swap! calls conj cmd)
                                              (result/ok {:exit-code 0 :stdout ""}))]
      [(call (recorded-remote-executor)) @calls])))

(defn- ^{:stratum 1} refused-before-any-command?
  "Whether RESULT is the :git-token-invalid refusal, without the token's
   value, and CALLS is empty."
  [[result calls]]
  (and (= :git-token-invalid (get-in result [:error :code]))
       (not (clojure.string/includes? (pr-str result) (str non-string-token)))
       (empty? calls)))

(defn- ^{:stratum 1} refused-listing-call
  "`listing-call` whose listing also sets `disallowed-key`."
  [call]
  (listing-call (result/ok {:exit-code 0
                            :stdout    (str "local\u0000remote.origin.url\n" recorded-clone-url "\u0000"
                                            "local\u0000" disallowed-key "\n" planted-pager "\u0000")})
                call))

(def ^{:stratum 1} ^:private stopped-listings
  "The listing's execute! result when the call's deadline stopped it, and
   when an interrupt did, each with `planted-pager` in what it had read,
   as [label listed catalog-key]."
  [["timed out" (assoc (result/ok {:exit-code runtime-process/timeout-exit-code
                                   :stdout planted-pager :stderr planted-pager})
                       :timed-out? true :captured {:stdout planted-pager :stderr planted-pager})
    :oci/workspace-config-listing-timed-out]
   ["interrupted" (result/ok {:exit-code runtime-process/interrupted-exit-code
                              :stdout planted-pager :stderr planted-pager})
    :oci/workspace-config-listing-interrupted]])

(deftest ^{:stratum 1} without-interrupt-keeps-an-interrupt-that-arrives-while-f-runs-test
  (testing "given an interrupt while this thread waits for (f) → (f) finishes
            without seeing it, its value is returned, and the interrupt is
            set again after"
    (let [^Thread waiter (Thread/currentThread)
          waiting (promise)
          taken   (promise)
          start   future-call
          ;; A future that signals when it is waited on, and when that wait
          ;; ends with an interrupt.
          watched (fn [task]
                    (reify clojure.lang.IDeref
                      (deref [_]
                        (deliver waiting true)
                        (try+ @task
                              (catch InterruptedException e
                                (deliver taken true)
                                (throw e))))))
          run     (with-redefs [future-call #(watched (start %))]
                    (oci-acq/without-interrupt
                     (fn []
                       (let [waiting? (deref waiting signal-wait-ms false)]
                         (.interrupt waiter)
                         {:waiting? waiting?
                          :taken?   (deref taken signal-wait-ms false)
                          :seen?    (.isInterrupted (Thread/currentThread))}))))
          ;; Read before `is`, which clears a pending interrupt.
          flag    (Thread/interrupted)]
      (is (= {:waiting? true :taken? true :seen? false} run))
      (is (true? flag)))))

(defn- ^{:stratum 1} cancel-once-started
  "A `future-cancel` that cancels only once STARTED is delivered. The
   deadline can fire before the future's thread begins the body; a body
   cancelled then never runs, so it never sees the interrupt."
  [started]
  (let [cancel future-cancel]
    (fn [f]
      (deref started body-start-wait-ms nil)
      (cancel f))))

(deftest ^{:stratum 1} bootstrap-workspace-returns-the-url-it-cloned-test
  (testing "bootstrap reports the URL it cloned: :https-url with a credential,
            the given :repo-url without one"
    (doseq [[token expected] [[fake-token "https://github.com/o/r.git"]
                              [nil "git@github.com:o/r.git"]]]
      (with-redefs [oci-git/resolve-git-token (fn [_url _opts] token)
                    oci-ctr/container-git-count  (fn [_ _ _] 0)
                    oci-ctr/exec-in-container (fn [_d _c cmd _opts _started]
                                                (result/ok {:exit-code 0
                                                            :stdout (cond
                                                                      (= ["git" "--version"] cmd) "git version 2.43.0\n"
                                                                      (some #{"for-each-ref"} cmd) "main\n"
                                                                      :else "")}))]
        (let [r ((private-fn 'bootstrap-workspace!) (docker-descriptor) "c1" "/workspace"
                                                    {:repo-url "git@github.com:o/r.git"})]
          (is (result/ok? r))
          (is (= expected (get-in r [:data :clone-url])) (str "token " (pr-str token))))))))

(deftest ^{:stratum 1} test-a-default-branch-error-names-no-address
  (testing "given a token, an scp address whose path holds a query and a fragment,
            cloned as https, and a clone that checks out no branch or one not
            UTF-8 → each error has its code and catalog text, and no part of
            the address"
    (doseq [[listed code] [["" :capsule-default-branch-unresolved]
                           ["caf\uFFFD\n" :capsule-default-branch-not-utf8]]]
      (with-redefs [oci-git/resolve-git-token (fn [_url _opts] fake-token)
                    oci-ctr/container-git-count  (fn [_ _ _] 0)
                    oci-ctr/exec-in-container (fn [_d _c cmd _opts _started]
                                                (result/ok {:exit-code 0
                                                            :stdout (cond
                                                                      (= ["git" "--version"] cmd) "git version 2.43.0\n"
                                                                      (some #{"for-each-ref"} cmd) listed
                                                                      :else "")}))]
        (let [r ((private-fn 'bootstrap-workspace!) (docker-descriptor) "c1" "/workspace"
                                                    {:repo-url "git@github.com:o/r.git?access_token=tok-4242#frag-4242"})]
          (is (= code (get-in r [:error :code])) (pr-str listed))
          (is (not (contains? (:error r) :data)) (pr-str listed))
          (is (not (re-find #"github|o/r|4242" (pr-str r))) (pr-str listed)))))))

;; ============================================================================
;; image-exists? (public)
;; ============================================================================
(deftest ^{:stratum 1} image-exists-nonexistent-test
  (testing "image-exists? returns false for nonexistent image"
    (with-redefs [oci-run/run-runtime
                  (fn [_d & _args]
                    {:exit 1 :out "" :err "No such image"})]
      (is (false? (oci-img/image-exists? (docker-descriptor)
                                         "nonexistent/image:never"))))))

;; ============================================================================
;; create-container — execution-plan interactions
;; ============================================================================
(deftest ^{:stratum 1} create-container-plan-without-profile-does-not-use-legacy-network-test
  (testing "an execution plan is authoritative even when it omits
            :network-profile"
    (let [captured (atom nil)]
      (with-redefs [oci-run/run-runtime-process
                    (fn [_d args & _]
                      (reset! captured (vec args))
                      {:exit 0 :out "cid\n" :err ""})]
        (oci-ctr/create-container (docker-descriptor) "c" "img" "/w" {} nil "bridge"
                                  :execution-plan {:image-digest "sha256:x" :mounts []})
        (let [args @captured]
          (is (not (some #{"--network"} args)))
          (is (not (some #{"bridge"} args))))))))

(deftest ^{:stratum 1} create-container-plan-network-profile-overrides-legacy-test
  (testing "an execution-plan WITH :network-profile drops the legacy network
            argument (profile drives networking via build-security-args)"
    (let [captured (atom nil)]
      (with-redefs [oci-run/run-runtime-process
                    (fn [_d args & _]
                      (reset! captured (vec args))
                      {:exit 0 :out "cid\n" :err ""})]
        (oci-ctr/create-container (docker-descriptor) "c" "img" "/w" {} nil "bridge"
                                  :execution-plan {:image-digest "sha256:x" :mounts []
                                                   :network-profile :none})
        (let [args @captured]
          (is (not (some #{"--network"} args)))
          (is (some #{"--network=none"} args)))))))

(deftest ^{:stratum 1} create-container-plan-memory-replaces-registry-default-test
  (testing "a plan memory limit emits one authoritative --memory argument"
    (let [captured (atom nil)]
      (with-redefs [oci-run/run-runtime-process
                    (fn [_d args & _]
                      (reset! captured (vec args))
                      {:exit 0 :out "cid\n" :err ""})]
        (oci-ctr/create-container (docker-descriptor) "c" "img" "/w" {} nil nil
                                  :execution-plan {:image-digest "sha256:x"
                                                   :mounts []
                                                   :memory-limit-mb 768})
        (is (= 1 (count (filter #{"--memory"} @captured))))
        (is (some #{"768m"} @captured))))))

(deftest ^{:stratum 1} create-container-pids-limit-test
  (testing "every container gets the registry's process limit"
    (is (= (str (registry/default :docker :pids-limit))
           (flag-value (capture-create-container-args (docker-descriptor))
                       "--pids-limit"))))
  (testing "a caller's :pids-limit replaces the default, as one argument"
    (let [args (capture-create-container-args
                (docker-descriptor)
                :resources {:pids-limit caller-pids-limit})]
      (is (= 1 (count (filter #{"--pids-limit"} args))))
      (is (= (str caller-pids-limit) (flag-value args "--pids-limit"))))))

(deftest ^{:stratum 1} a-launch-attempt-labels-its-container-and-removes-only-that-test
  (testing "given an attempt → its container carries the attempt label; without one → no label"
    (is (= "ai.miniforge.launch-attempt=a-1"
           (flag-value (capture-create-container-args (docker-descriptor) :attempt "a-1") "--label")))
    (is (not-any? #{"--label"} (capture-create-container-args (docker-descriptor)))))
  (let [calls (atom [])
        removal (fn [responses]
                  (reset! calls [])
                  (with-redefs [oci-run/run-runtime-timed
                                (fn [_timeout _descriptor & args]
                                  (swap! calls conj (vec args))
                                  (get responses (vec args) {:exit 0 :out "" :err ""}))]
                    (get-in (oci-ctr/remove-attempt-containers (docker-descriptor) "a-1") [:data :released?])))
        listing ["ps" "-a" "-q" "--no-trunc" "--filter" "label=ai.miniforge.launch-attempt=a-1"]
        id1     (apply str (repeat 64 "a"))
        id2     (apply str (repeat 64 "b"))]
    (testing "given the attempt's containers listed by full id → each is removed by that id, and released"
      (is (true? (removal {listing {:exit 0 :out (str id1 "\n" id2 "\n") :err ""}})))
      (is (= [listing ["rm" "-f" id1] ["rm" "-f" id2]] @calls)))
    (testing "given none listed → released, and nothing removed"
      (is (true? (removal {})))
      (is (= [listing] @calls)))
    (testing "given the list fails → not released, and nothing removed"
      (is (false? (removal {listing {:exit 125 :out "" :err "no runtime"}})))
      (is (= [listing] @calls)))
    (testing "given a removal fails → not released"
      (is (false? (removal {listing {:exit 0 :out (str id1 "\n") :err ""}
                            ["rm" "-f" id1] {:exit 1 :out "" :err "busy"}}))))))

(deftest ^{:stratum 1} create-container-plan-env-replaces-legacy-env-test
  (testing "plan env is authoritative when present; partial plans retain legacy env"
    (let [captured (atom nil)
          run! (fn [plan]
                 (with-redefs [oci-run/run-runtime-process
                               (fn [_d args & _]
                                 (reset! captured (slurp (env-file-path args)))
                                 {:exit 0 :out "cid\n" :err ""})]
                   (oci-ctr/create-container
                    (docker-descriptor) "c" "img" "/w" {"SOURCE" "legacy"} nil nil
                    :execution-plan plan)
                   @captured))]
      (is (= "SOURCE=plan\n" (run! {:env {"SOURCE" "plan"}})))
      (is (= "SOURCE=legacy\n" (run! {}))))))

(deftest ^{:stratum 1} create-container-runs-plan-command-test
  (testing "the container command comes from the plan's :command, defaulting
            to the keep-alive when absent"
    (let [captured (atom nil)]
      (with-redefs [oci-run/run-runtime-process
                    (fn [_d args & _]
                      (reset! captured (vec args))
                      {:exit 0 :out "cid\n" :err ""})]
        (oci-ctr/create-container (docker-descriptor) "c" "img" "/w" {} nil nil
                                  :execution-plan {:image-digest "sha256:x" :mounts []
                                                   :command ["bb" "run" "task"]})
        (is (= ["bb" "run" "task"] (subvec @captured (- (count @captured) 3))))
        (oci-ctr/create-container (docker-descriptor) "c" "img" "/w" {} nil nil)
        (is (= ["sleep" "infinity"] (subvec @captured (- (count @captured) 2))))))))

;; ============================================================================
;; container-image-digest
;; ============================================================================
(deftest ^{:stratum 1} container-image-digest-returns-sha-on-success-test
  (testing "returns trimmed digest string when inspect succeeds"
    (with-redefs [oci-run/run-runtime
                  (fn [_d & _args]
                    {:exit 0 :out "sha256:abc123def456\n" :err ""})]
      (is (= "sha256:abc123def456"
             (oci-img/container-image-digest (docker-descriptor) "my-container"))))))

(deftest ^{:stratum 1} image-env-reads-the-image-env-test
  (testing "image-env inspects the given image's Config.Env, one JSON string
            per entry, so a value with a line break reads back whole; nil
            on failure"
    (let [seen (atom nil)]
      (with-redefs [oci-run/run-runtime
                    (fn [_d & args]
                      (reset! seen args)
                      {:exit 0 :err ""
                       :out  "\"PATH=/bin\"\n\"PEM=-----BEGIN\\nkey==\"\n\"GH_TOKEN=t\"\n"})]
        (is (= {"PATH" "/bin" "PEM" "-----BEGIN\nkey==" "GH_TOKEN" "t"}
               (oci-img/image-env (docker-descriptor) "sha256:abc")))
        (is (= ["image" "inspect" "sha256:abc"
                "--format" "{{range .Config.Env}}{{json .}}{{println}}{{end}}"]
               @seen))))
    (with-redefs [oci-run/run-runtime (fn [& _] {:exit 1 :out "" :err "no such image"})]
      (is (nil? (oci-img/image-env (docker-descriptor) "sha256:abc"))))))

(deftest ^{:stratum 1} container-image-digest-normalizes-podman-bare-hex-test
  (testing "Podman prints the image ID as bare 64-hex; the digest is
            normalized to the sha256:-prefixed form the gate expects"
    (let [hex (apply str (repeat 64 \a))]
      (with-redefs [oci-run/run-runtime
                    (fn [_d & _args]
                      {:exit 0 :out (str hex "\n") :err ""})]
        (is (= (str "sha256:" hex)
               (oci-img/container-image-digest (podman-descriptor) "my-container")))))))

(deftest ^{:stratum 1} image-config-digest-normalizes-podman-bare-hex-test
  (testing "image-config-digest applies the same normalization on image IDs"
    (let [hex (apply str (repeat 64 \a))]
      (with-redefs [oci-run/run-runtime
                    (fn [_d & _args]
                      {:exit 0 :out (str hex "\n") :err ""})]
        (is (= (str "sha256:" hex)
               (oci-img/image-config-digest (podman-descriptor) "img:tag")))))))

(deftest ^{:stratum 1} image-config-digest-passes-docker-prefixed-form-through-test
  (testing "Docker's already-prefixed sha256:<hex> ID is returned unchanged"
    (let [digest (str "sha256:" (apply str (repeat 64 \b)))]
      (with-redefs [oci-run/run-runtime
                    (fn [_d & _args]
                      {:exit 0 :out (str digest "\n") :err ""})]
        (is (= digest
               (oci-img/image-config-digest (docker-descriptor) "img:tag")))))))

(deftest ^{:stratum 1} container-image-digest-returns-nil-on-nonzero-exit-test
  (testing "returns nil when inspect exits non-zero"
    (with-redefs [oci-run/run-runtime
                  (fn [_d & _args]
                    {:exit 1 :out "" :err "No such container"})]
      (is (nil? (oci-img/container-image-digest (docker-descriptor) "missing"))))))

(deftest ^{:stratum 1} container-image-digest-returns-nil-on-empty-output-test
  (testing "returns nil when inspect output is blank"
    (with-redefs [oci-run/run-runtime
                  (fn [_d & _args]
                    {:exit 0 :out "  \n" :err ""})]
      (is (nil? (oci-img/container-image-digest (docker-descriptor) "empty-out"))))))

(deftest ^{:stratum 1} container-image-digest-returns-nil-on-exception-test
  (testing "returns nil when run-runtime throws"
    (with-redefs [oci-run/run-runtime
                  (fn [_d & _args]
                    (throw (ex-info "Runtime not found" {})))]
      (is (nil? (oci-img/container-image-digest (docker-descriptor) "any-container"))))))

;; ============================================================================
;; persist-workspace!
;; ============================================================================
(deftest ^{:stratum 1} persist-workspace-with-changes-test
  (testing "persist-workspace! commits and pushes when there are dirty files"
    (let [commands (atom [])
          executor (oci-cli/create-docker-executor {:image "test:latest"})]
      (with-redefs [oci-ctr/exec-in-container
                    (fn [_descriptor _env-id cmd _opts _started]
                      (swap! commands conj cmd)
                      (cond
                        (= cmd "git status --porcelain")
                        {:data {:exit-code 0 :stdout "M src/core.clj\n"}}

                        (= cmd "git rev-parse HEAD")
                        {:data {:exit-code 0 :stdout "abc123\n"}}

                        :else
                        {:data {:exit-code 0 :stdout "" :stderr ""}}))]
        (let [result (proto/persist-workspace! executor "container-1"
                                               {:branch "task/test-123"
                                                :message "implement completed"
                                                :workdir "/workspace"})]
          (is (true? (get-in result [:data :persisted?])))
          (is (= "abc123" (get-in result [:data :commit-sha])))
          (is (some #(= "git add -A" %) @commands))
          (is (some #(cmd-contains? % "-c commit.gpgsign=false commit") @commands)
              "the persist commit runs unsigned")
          (is (some #(cmd-contains? % "git push") @commands)))))))

;; ============================================================================
;; restore-workspace!
;; ============================================================================
(deftest ^{:stratum 1} restore-workspace-test
  (testing "restore-workspace! fetches and checks out task branch"
    (let [commands (atom [])
          executor (oci-cli/create-docker-executor {:image "test:latest"})]
      (with-redefs [oci-ctr/exec-in-container
                    (fn [_descriptor _env-id cmd _opts _started]
                      (swap! commands conj cmd)
                      (if (= cmd "git rev-parse HEAD")
                        {:data {:exit-code 0 :stdout "def456\n"}}
                        {:data {:exit-code 0 :stdout "" :stderr ""}}))]
        (let [result (proto/restore-workspace! executor "container-1"
                                               {:branch "task/test-123"
                                                :workdir "/workspace"})]
          (is (true? (get-in result [:data :restored?])))
          (is (= "def456" (get-in result [:data :commit-sha])))
          (is (some #(cmd-contains? % "git fetch") @commands))
          (is (some #(cmd-contains? % "git checkout") @commands)))))))

(deftest ^{:stratum 1} create-container-never-pulls-test
  (testing "the run argv of every runtime in the registry carries that
            runtime's :no-pull flag, so a missing image fails the run instead
            of being pulled"
    (doseq [kind (registry/known-kinds)]
      (let [args (capture-create-container-args {:runtime/kind kind})]
        (is (= ["run" "-d" "--pull=never"] (take 3 args)) (str kind))))))

(deftest ^{:stratum 1} test-a-plans-time-limit-reaches-the-container-as-its-entrypoint
  (doseq [kind supported-kinds-under-test]
    (testing (str "runtime " kind)
      (testing "  given a plan with a time limit → its keep-alive command is the
                container's entrypoint, so an image ENTRYPOINT that ignores
                its arguments cannot replace it"
        (let [args (capture-create-container-args
                    (descriptor-for-kind kind)
                    :execution-plan time-limited-plan)]
          (is (= ["--entrypoint" "/bin/sleep" "alpine" "120"] (take-last 4 args)))
          (is (not-any? #{"--stop-timeout"} args))))

      (testing "  given no plan → the container keeps running until released"
        (let [args (capture-create-container-args (descriptor-for-kind kind))]
          (is (= ["alpine" "sleep" "infinity"] (take-last 3 args)))
          (is (not-any? #{"--stop-timeout" "--entrypoint"} args)))))))

(deftest ^{:stratum 1} bootstrap-workspace-command-failure-returns-error-result-test
  (testing "bootstrap command failures are returned as result data"
    (let [bootstrap-workspace! (private-fn 'bootstrap-workspace!)
          exec-results (atom [{:data {:exit-code 1
                                      :stderr "fatal: could not read password\n"}}])]
      (with-redefs [oci-ctr/exec-in-container
                    (fn [_descriptor _container-id _cmd _opts _started]
                      (let [r (first @exec-results)]
                        (swap! exec-results rest)
                        r))]
        (let [result (bootstrap-workspace! (docker-descriptor)
                                           "container-1"
                                           "/workspace"
                                           {:repo-url "https://github.com/o/r.git"
                                            :branch "main"})]
          (is (result/err? result))
          (is (= :container-command-failed (:code (:error result))))
          (is (clojure.string/includes? (:message (:error result))
                                        "Workspace bootstrap failed"))
          (is (clojure.string/includes? (get-in result [:error :data :stderr])
                                        "could not read password")))))))

(deftest ^{:stratum 1} bootstrap-workspace-authenticates-http-userinfo-test
  (testing "an http URL's user:password@ is stripped from the clone URL and
            still authenticates the clone"
    (let [envs (atom [])]
      (with-redefs [oci-git/resolve-git-token (fn [_url _opts] nil)
                    oci-ctr/container-git-count  (fn [_ _ _] 0)
                    oci-ctr/exec-in-container (fn [_d _c cmd opts _started]
                                                (swap! envs conj [cmd (:env opts)])
                                                (result/ok {:exit-code 0 :stdout ""}))]
        ((private-fn 'bootstrap-workspace!) (docker-descriptor) "c1" "/workspace"
                                            {:repo-url "http://bob:pw@git.example.com/r.git"})
        (let [[cmd env] (first (filter #(some #{"clone"} (first %)) @envs))]
          (is (some #{"http://git.example.com/r.git"} cmd))
          (is (some #{(str "Authorization: Basic " (basic-auth "bob" "pw"))} (vals env))))))))

(deftest ^{:stratum 1} test-a-bootstrap-refuses-a-token-that-is-not-a-string
  (testing "given a resolved token that is not a string → the bootstrap fails
            with :git-token-invalid and runs no command"
    (let [cmds (atom [])]
      (with-redefs [oci-git/resolve-git-token (fn [_url _opts] 4242)
                    oci-ctr/exec-in-container (fn [_d _c cmd _opts _started]
                                                (swap! cmds conj cmd)
                                                (result/ok {:exit-code 0 :stdout ""}))]
        (let [r ((private-fn 'bootstrap-workspace!) (docker-descriptor) "c1" "/workspace"
                                                    {:repo-url "https://github.com/o/r.git"})]
          (is (= :git-token-invalid (get-in r [:error :code])))
          (is (empty? @cmds)))))))

(deftest ^{:stratum 1} bootstrap-workspace-refuses-git-older-than-2-31-test
  (testing "an image whose git ignores GIT_CONFIG_COUNT fails with a clear
            error before any clone"
    (let [cmds (atom [])]
      (with-redefs [oci-git/resolve-git-token (fn [_url _opts] "tok")
                    oci-ctr/exec-in-container (fn [_d _c cmd _opts _started]
                                                (swap! cmds conj cmd)
                                                (result/ok {:exit-code 0 :stdout "git version 2.30.2\n"}))]
        (let [r ((private-fn 'bootstrap-workspace!) (docker-descriptor) "c1" "/workspace"
                                                    {:repo-url "https://github.com/o/r.git"})]
          (is (= :git-too-old (get-in r [:error :code])))
          (is (clojure.string/includes? (get-in r [:error :message]) "2.30.2"))
          (is (= [["git" "--version"]] @cmds)))))))

;; Only its fixture changed: a clean listing (`after-clean-listing`) for the config check.
(deftest ^{:stratum 1} persist-workspace-authenticates-remote-calls-only-test
  (testing "with a recorded remote, only ls-remote and push get the
            credential, with hooks off, and both target the recorded URL
            rather than the capsule's origin; add/commit (which run
            workspace hooks) never see it"
    (let [executor (recorded-remote-executor)
          calls    (atom [])]
      (with-redefs [oci-git/resolve-git-token (fn [_url _opts] fake-token)
                    oci-ctr/container-git-count  (fn [_ _ _] 0)
                    oci-ctr/stop-container    (fn [& _] {:exit 0})
                    oci-ctr/remove-container  (fn [& _] (result/ok {:released? true}))
                    oci-ctr/exec-in-container
                    (after-clean-listing
                     (fn [_d _id cmd opts _started]
                       (swap! calls conj [cmd opts])
                       {:data {:exit-code 0
                               :stdout (cond
                                         (= cmd "git status --porcelain") " M f"
                                         (and (vector? cmd) (some #{"ls-remote"} cmd))
                                         "sha\trefs/heads/task/x\n"
                                         :else "sha")}}))]
        (is (true? (get-in (proto/persist-workspace! executor "c1" {:branch "task/x"})
                           [:data :persisted?])))
        (let [authed (credentialed-calls @calls)]
          (is (= [["git" "ls-remote" "https://github.com/o/r.git" "refs/heads/task/x"]
                  ["git" "push" "--force-with-lease=task/x:sha" "https://github.com/o/r.git"
                   "HEAD:task/x"]]
                 (map first authed)))
          (is (every? #(= (str "Authorization: Basic " (basic-auth "x-access-token" fake-token))
                          (get (git-config-of (:env (second %))) "http.https://github.com/.extraheader"))
                      authed))
          (is (every? #(= "/dev/null" (get (git-config-of (:env (second %))) "core.hooksPath"))
                      authed)))
        (proto/release-environment! executor "c1")
        (is (= {} @(:git-remotes executor)))))))

;; Only its fixture changed: a clean listing (`after-clean-listing`) for the config check.
(deftest ^{:stratum 1} restore-workspace-fetches-recorded-url-test
  (testing "with a recorded remote, restore fetches the recorded URL into
            origin's tracking ref, with the credential on the fetch alone"
    (let [calls (atom [])]
      (with-redefs [oci-git/resolve-git-token (fn [_url _opts] fake-token)
                    oci-ctr/container-git-count  (fn [_ _ _] 0)
                    oci-ctr/exec-in-container
                    (after-clean-listing
                     (fn [_d _id cmd opts _started]
                       (swap! calls conj [cmd opts])
                       {:data {:exit-code 0 :stdout "sha"}}))]
        (is (true? (get-in (proto/restore-workspace! (recorded-remote-executor) "c1"
                                                     {:branch "task/x"})
                           [:data :restored?])))
        (is (= [["git" "fetch" "https://github.com/o/r.git"
                 "+refs/heads/task/x:refs/remotes/origin/task/x"]]
               (map first (credentialed-calls @calls))))))))

(deftest ^{:stratum 1} container-git-count-reads-whole-entries-test
  (testing "the container's GIT_CONFIG_COUNT comes from whole env entries,
            so a later multi-line value holding a count line cannot change it"
    (let [args (atom nil)]
      (with-redefs [oci-run/run-runtime-timed
                    (fn [_ms _d & a]
                      (reset! args a)
                      (inspect-env-result "GIT_CONFIG_COUNT=1"
                                          "GIT_CONFIG_KEY_0=http.extraHeader"
                                          "GIT_CONFIG_VALUE_0=a\nb"
                                          "BANNER=hi\nGIT_CONFIG_COUNT=7"))]
        (is (= 1 ((private-fn 'container-git-count) (docker-descriptor) "c1" nil)))
        (is (= ["inspect" "--format" "{{range .Config.Env}}{{json .}}{{println}}{{end}}" "c1"] @args))))))

(deftest ^{:stratum 1} runtime-runners-stop-a-child-past-the-capture-limit-test
  (testing "a child that writes without end is stopped once a stream passes
            the capture limit, and both runners fail with the output-limit
            exit code instead of returning cut output"
    (with-redefs [runtime-process/drain-stream small-capture-drain]
      (let [expected-err (runtime-messages/t :oci/output-limit
                                             {:bytes small-capture-bytes})
            text-result  ((private-fn 'run-runtime-timed) stop-deadline-ms endless-writer)
            bytes-result ((private-fn 'run-runtime-process-timed) stop-deadline-ms endless-writer [])]
        (doseq [r [text-result bytes-result]]
          (is (= runtime-process/output-limit-exit-code (:exit r)))
          (is (= "" (:out r)))
          (is (= expected-err (:err r))))
        (is (zero? (alength ^bytes (:out-bytes bytes-result))))))))

(deftest ^{:stratum 1} test-persist-and-restore-refuse-git-older-than-2-31-after-only-the-version-read
  (testing "given a capsule whose git is 2.30.9 → persist fails at its first remote call and restore
            at its fetch, each with the :git-too-old text, after the version read and before the
            listing or any network command"
    (doseq [[code call] [[:persist-pending-failed #(proto/persist-workspace! % "c1" {:branch "task/x"})]
                         [:restore-fetch-failed #(proto/restore-workspace! % "c1" {:branch "task/x"})]]]
      (let [[r calls] (listing-call (result/ok {:exit-code 0 :stdout "git version 2.30.9\n"})
                                    (result/ok {:exit-code 0 :stdout ""})
                                    call)]
        (is (= code (get-in r [:error :code])) (pr-str r))
        (is (= (runtime-messages/t :oci/git-too-old {:version "git version 2.30.9"}) (get-in r [:error :message])) (pr-str r))
        (is (= [capsule-config/version-argv] (filter #{capsule-config/version-argv capsule-config/listing-argv} calls))
            (pr-str calls))
        (is (not-any? oci-git/git-network-command? calls) (pr-str calls))))))

(deftest ^{:stratum 1} test-a-stopped-version-read-fails-persist-and-restore-naming-the-version-read
  (testing "given a version read the deadline or an interrupt stopped → persist fails at its first
            remote call and restore at its fetch, each with the version read's text, never the
            listing's, and neither the listing nor a network command ran"
    (doseq [[label versioned k listing-k] stopped-version-reads
            [code call] [[:persist-pending-failed #(proto/persist-workspace! % "c1" {:branch "task/x"})]
                         [:restore-fetch-failed #(proto/restore-workspace! % "c1" {:branch "task/x"})]]]
      (let [[r calls] (listing-call versioned (result/ok {:exit-code 0 :stdout ""}) call)]
        (is (= code (get-in r [:error :code])) (str label " " (pr-str r)))
        (is (= (runtime-messages/t k) (get-in r [:error :message])) label)
        (is (not= (runtime-messages/t listing-k) (get-in r [:error :message])) label)
        (is (= [capsule-config/version-argv]
               (filter #{capsule-config/version-argv capsule-config/listing-argv} calls))
            label)
        (is (not-any? oci-git/git-network-command? calls) label)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-refused-token-fails-a-credentialed-command-before-it-runs
  (testing "given a later resolution that refuses the token → execute! with
            :git-credentials? returns :git-token-invalid and runs nothing"
    (let [r (refused-token-call #(proto/execute! % "c1" ["git" "push"] {:git-credentials? true}))]
      (is (refused-before-any-command? r) (pr-str r)))))

(deftest ^{:stratum 2} test-a-refused-token-fails-persist-before-any-git-command
  (testing "given a later resolution that refuses the token → a pushing
            persist returns :git-token-invalid and runs nothing"
    (let [r (refused-token-call #(proto/persist-workspace! % "c1" {:branch "task/x"}))]
      (is (refused-before-any-command? r) (pr-str r)))))

(deftest ^{:stratum 2} test-a-refused-token-fails-restore-before-any-git-command
  (testing "given a later resolution that refuses the token → restore
            returns :git-token-invalid and runs nothing"
    (let [r (refused-token-call #(proto/restore-workspace! % "c1" {:branch "task/x"}))]
      (is (refused-before-any-command? r) (pr-str r)))))

(deftest ^{:stratum 2} test-a-persist-push-is-refused-on-a-disallowed-workspace-key-before-any-push
  (testing "given a workspace config setting a key outside the allowlist → a pushing persist
            fails at its first remote call, naming the key and not its value, and no ls-remote
            or push runs"
    (let [[r calls] (refused-listing-call #(proto/persist-workspace! % "c1" {:branch "task/x"}))]
      (is (= :persist-pending-failed (get-in r [:error :code])) (pr-str r))
      (is (clojure.string/includes? (get-in r [:error :message]) disallowed-key))
      (is (not (clojure.string/includes? (pr-str r) planted-pager)))
      (is (some #{capsule-config/listing-argv} calls) "the listing ran")
      (is (not-any? oci-git/git-network-command? calls)))))

(deftest ^{:stratum 2} test-a-restore-fetch-is-refused-on-a-disallowed-workspace-key-before-it-runs
  (testing "given a workspace config setting a key outside the allowlist → restore fails at
            its fetch, naming the key and not its value, and no fetch runs"
    (let [[r calls] (refused-listing-call #(proto/restore-workspace! % "c1" {:branch "task/x"}))]
      (is (= :restore-fetch-failed (get-in r [:error :code])) (pr-str r))
      (is (clojure.string/includes? (get-in r [:error :message]) disallowed-key))
      (is (not (clojure.string/includes? (pr-str r) planted-pager)))
      (is (some #{capsule-config/listing-argv} calls) "the listing ran")
      (is (not-any? oci-git/git-network-command? calls)))))

(deftest ^{:stratum 2} test-a-stopped-listing-fails-persist-and-restore-naming-the-stop
  (testing "given a listing the deadline or an interrupt stopped → persist fails at its first
            remote call and restore at its fetch, each with the catalog text naming the stop,
            none of the listing's output, and no network command run"
    (doseq [[label listed k] stopped-listings
            [code call] [[:persist-pending-failed #(proto/persist-workspace! % "c1" {:branch "task/x"})]
                         [:restore-fetch-failed #(proto/restore-workspace! % "c1" {:branch "task/x"})]]]
      (let [[r calls] (listing-call listed call)]
        (is (= code (get-in r [:error :code])) (str label " " (pr-str r)))
        (is (= (runtime-messages/t k) (get-in r [:error :message])) label)
        (is (not (clojure.string/includes? (pr-str r) planted-pager)) label)
        (is (not-any? oci-git/git-network-command? calls) label)))))

(deftest ^{:stratum 2} with-acquisition-timeout-cancels-the-future-on-timeout-test
  (testing "the inner future is cancelled when the deadline fires"
    ;; The body runs an inner sleep that records `cancelled?` via
    ;; InterruptedException. After the outer deadline fires,
    ;; future-cancel interrupts the worker thread and the catch
    ;; branch flips the flag. Assert the flag — without this the
    ;; test passed even if cancellation regressed.
    (let [started (promise)
          cancelled? (promise)
          deadline-ms 50
          result (with-redefs [future-cancel (cancel-once-started started)]
                   (oci-acq/with-acquisition-timeout
                     deadline-ms
                     (fn []
                       (deliver started true)
                       (try
                         (Thread/sleep 5000)
                         :never
                         (catch InterruptedException _
                           (deliver cancelled? true)
                           :interrupted)))
                     (constantly nil)))]
      (is (= :timeout (:code (:error result))))
      (is (= true (deref cancelled? 2000 :no-interrupt))
          "future-cancel must propagate InterruptedException into the body"))))

(deftest ^{:stratum 2} with-acquisition-timeout-hands-a-late-result-to-abandon-test
  (testing "a body that finishes after the deadline, ok, hands its result to
            abandon! on its own thread with the interrupt flag clear, while
            the caller gets the timeout; a body that finishes in time is
            not abandoned"
    (let [late      {:ok? true :data {:environment-id "late"}}
          started   (promise)
          abandoned (promise)
          r         (with-redefs [future-cancel (cancel-once-started started)]
                      (oci-acq/with-acquisition-timeout
                        50
                        (fn []
                          (deliver started true)
                          (try (Thread/sleep 5000) (catch InterruptedException _))
                          late)
                        (fn [x] (deliver abandoned [x (.isInterrupted (Thread/currentThread))]))))]
      (is (= :timeout (get-in r [:error :code])))
      (is (= [late false] (deref abandoned 2000 :not-abandoned))))
    (let [abandoned (atom [])]
      (is (= :done (oci-acq/with-acquisition-timeout 5000 (fn [] :done) #(swap! abandoned conj %))))
      (is (= [] @abandoned)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli-test)
  :leave-this-here)
