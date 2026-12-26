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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli-security-gate-test
  "Capsule security gate: unit tests for `security-gate-check`, the gate step
   `acquire-environment!` runs on the resolved plan before launch. The digest
   resolver is injected, so these exercise the gate decision (block / warn /
   review / pass) without a container runtime."
  (:require
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.dag-executor.execution-plan :as execution-plan]
   [ai.miniforge.dag-executor.protocols.executor :as proto]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli :as oci-cli]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.capsule-git :as cap-git]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.container :as oci-ctr]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.git-helper :as git-helper]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.image :as oci-img]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.acquisition :as oci-acq]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.launch :as oci-gate]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private valid-digest (str "sha256:" (apply str (repeat 64 \a))))

(def ^{:stratum 0} ^:private rootless-descriptor {:runtime/capabilities #{:rootless}})

(def ^{:stratum 0} ^:private rooted-descriptor {:runtime/capabilities #{}})

(def ^{:stratum 0} ^:private base-env {:workdir "/workspace" :mounts []})

(def ^{:stratum 0} ^:private one-second-ms
  "A time limit of exactly one second, in milliseconds: the keep-alive
   rounding tests go one millisecond past it."
  1000)

(def ^{:stratum 0} ^:private sleep-path
  "The time-limited keep-alive's absolute path."
  "/bin/sleep")

(def ^{:stratum 0} ^:private shadowing-path
  "A task's PATH that puts a workspace directory, which could hold its own
   `sleep`, before the system's."
  "/workspace/bin:/usr/bin:/bin")

(def ^{:stratum 0} ^:private largest-task-seconds
  "The largest task timeout `invalid-timeout?` accepts: its milliseconds
   fit a signed 64-bit long."
  (quot Long/MAX_VALUE 1000))

(defn- ^{:stratum 0} err-rules [r] (set (map :security/rule (get-in r [:error :data :security/findings]))))

(def ^{:stratum 0} ^:private proxy-blanks
  "The empty proxy variables every :untrusted plan sets."
  (zipmap ["HTTP_PROXY" "HTTPS_PROXY" "FTP_PROXY" "ALL_PROXY" "NO_PROXY"
           "http_proxy" "https_proxy" "ftp_proxy" "all_proxy" "no_proxy"]
          (repeat "")))

(defn- ^{:stratum 0} set-env
  "A plan's :env without its empty values."
  [plan]
  (into {} (remove (comp #{""} val)) (:env plan)))

(defn- ^{:stratum 0} gate-check-without-image-env
  "`security-gate-check` for an image whose ENV is empty."
  [descriptor image env-config digest-fn]
  (oci-gate/security-gate-check descriptor image env-config digest-fn (constantly {})))

(defn- ^{:stratum 0} rootless-executor
  "An executor on a rootless runtime that has recorded no remote yet."
  []
  (oci-cli/map->OciCliExecutor
   {:descriptor  {:runtime/kind :docker :runtime/capabilities #{:rootless}}
    :image       "task-runner:latest"
    :git-remotes (atom {})}))

(deftest ^{:stratum 0} release-keeps-git-remote-until-removed-test
  (testing "the recorded remote survives a release whose container removal
            failed, so the capsule's work can still be persisted, and goes
            once removal succeeds"
    (let [remote   {:repo-url "https://github.com/o/r.git" :https-url "https://github.com/o/r.git"
                    :clone-url "https://github.com/o/r.git" :host-kind :github}
          executor (oci-cli/map->OciCliExecutor
                    {:descriptor  {:runtime/kind :docker}
                     :git-remotes (atom {"c1" remote})})
          removed? (atom false)]
      (with-redefs [oci-ctr/stop-container   (fn [& _] {:exit 0})
                    oci-ctr/remove-container (fn [& _] (result/ok {:released? @removed?}))]
        (proto/release-environment! executor "c1")
        (is (= {"c1" remote} @(:git-remotes executor)))
        (reset! removed? true)
        (proto/release-environment! executor "c1")
        (is (= {} @(:git-remotes executor)))))))

(def ^{:stratum 0} ^:private six-hours-ms (* 6 60 60 1000))

(defn- ^{:stratum 0} task-timeout [seconds]
  {:resources {:resources/timeout-seconds seconds}})

(def ^{:stratum 0} ^:private launch-ms
  "The clock at launch in the time-limit tests."
  70000)

(def ^{:stratum 0} ^:private launch-deadline-ms
  "A run deadline `left-at-launch-ms` after `launch-ms`."
  100000)

(def ^{:stratum 0} ^:private left-at-launch-ms 30000)

(def ^{:stratum 0} ^:private sooner-limit-ms 5000)

(def ^{:stratum 0} ^:private short-task-seconds 10)

(def ^{:stratum 0} ^:private short-task-ms 10000)

(def ^{:stratum 0} ^:private long-task-seconds 7200)

(def ^{:stratum 0} ^:private acquisition-default-ms 1000)

(def ^{:stratum 0} ^:private acquisition-setting-ms
  "The executor's acquisition timeout in the acquisition-timeout tests."
  120000)

(def ^{:stratum 0} ^:private invalid-task-seconds
  "Task timeouts that are not a positive whole number of seconds within
   the launch limit."
  [0 -5 1.5 "60" nil (inc (quot Long/MAX_VALUE 1000))])

(defn- ^{:stratum 0} acquire-stubbed
  "acquire-environment! on EXECUTOR with DEADLINE-MS, the runtime stubbed:
   the image is present, RESOLVE! gives its digest, READ-ENV! (when given)
   runs as the image's ENV is read, and each container starts, its launch
   plan added to LAUNCHED."
  [executor launched deadline-ms resolve! & [read-env!]]
  (with-redefs [oci-img/image-exists?          (fn [_ _] true)
                git-helper/launch!             (fn [& _] (result/ok nil))
                oci-img/resolve-image-digest!  (fn [_ _] (resolve!))
                oci-img/image-env              (fn [_ _] (some-> read-env! (apply [])) {})
                oci-ctr/create-container       (fn [_d container-name _image _workdir
                                                    _env _resources _network
                                                    & {:keys [execution-plan]}]
                                                 (swap! launched conj execution-plan)
                                                 (result/ok {:container-id "c1"
                                                             :container-name container-name}))
                oci-img/container-image-digest (constantly nil)]
    (proto/acquire-environment! executor "abcd1234efgh"
                                {:workdir "/workspace" :deadline-ms deadline-ms})))

(def ^{:stratum 0} ^:private deadline-lead-ms
  "How far ahead of the launch a test deadline is: ten minutes, far longer
   than a stubbed acquire takes."
  600000)

(def ^{:stratum 0} ^:private pull-ms
  "How long a stubbed image resolve, as after a pull, moves the clock on."
  20000)

(def ^{:stratum 0} ^:private env-read-ms
  "How long a stubbed read of the image's ENV moves the clock on."
  15000)

(def ^{:stratum 0} ^:private near-deadline-ms
  "A deadline that passes during a `pull-ms` resolve or an `env-read-ms`
   ENV read."
  10000)

(def ^{:stratum 0} ^:private acquire-deadline-ms
  "A deadline a minute ahead, sooner than the 120 s acquisition timeout."
  60000)

(def ^{:stratum 0} ^:private acquire-bound-floor-ms
  "The least bound the acquire should get for `acquire-deadline-ms`,
   allowing for the time the test takes to get there."
  50000)

(def ^{:stratum 0} ^:private imminent-deadline-ms
  "A deadline 40 ms ahead, reached while a step runs."
  40)

(def ^{:stratum 0} ^:private stalled-step-ms
  "How long a stubbed step waits for its interrupt before it gives up."
  2000)

(def ^{:stratum 0} ^:private prompt-return-ms
  "Well under `stalled-step-ms`: an acquire stopped at its deadline returns
   by then."
  1000)

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-deadline-has-passed-once-no-time-is-left
  (testing "given the clock before the deadline → not passed"
    (is (false? (oci-gate/deadline-passed? {:deadline-ms launch-deadline-ms} (dec launch-deadline-ms)))))
  (testing "given the clock at the deadline → passed"
    (is (true? (oci-gate/deadline-passed? {:deadline-ms launch-deadline-ms} launch-deadline-ms))))
  (testing "given no deadline → never passed"
    (is (false? (oci-gate/deadline-passed? {} launch-deadline-ms)))
    (is (false? (oci-gate/deadline-passed? nil launch-deadline-ms)))))

(deftest ^{:stratum 1} test-the-acquisition-timeout-is-its-setting-or-a-sooner-deadline
  (testing "given no deadline → the acquisition timeout is unchanged"
    (is (= acquisition-setting-ms (oci-gate/acquisition-timeout-ms {} acquisition-setting-ms launch-ms)))
    (is (= sooner-limit-ms (oci-gate/acquisition-timeout-ms {:acquisition-timeout-ms sooner-limit-ms}
                                                            acquisition-setting-ms launch-ms)))
    (is (zero? (oci-gate/acquisition-timeout-ms {:acquisition-timeout-ms 0} acquisition-setting-ms launch-ms))))
  (testing "given a deadline sooner than the timeout → the time left, with or without a timeout"
    (is (= left-at-launch-ms (oci-gate/acquisition-timeout-ms {:deadline-ms launch-deadline-ms}
                                                              acquisition-setting-ms launch-ms)))
    (is (= left-at-launch-ms (oci-gate/acquisition-timeout-ms {:deadline-ms launch-deadline-ms :acquisition-timeout-ms 0}
                                                              acquisition-setting-ms launch-ms))))
  (testing "given a timeout sooner than the deadline → the timeout"
    (is (= sooner-limit-ms (oci-gate/acquisition-timeout-ms {:deadline-ms launch-deadline-ms
                                                             :acquisition-timeout-ms sooner-limit-ms}
                                                            acquisition-setting-ms launch-ms)))))

(deftest ^{:stratum 1} test-the-gate-gives-the-time-left-and-refuses-a-passed-deadline
  (let [now (atom launch-ms)
        cfg {:deadline-ms launch-deadline-ms}]
    (testing "given time left when the gate runs → that time as the limit"
      (is (= left-at-launch-ms (:time-limit-ms (oci-gate/gate-before-deadline cfg (fn [] @now) identity)))))
    (testing "given a deadline that passes while the gate runs → :timeout, nothing launched"
      (is (= :timeout (get-in (oci-gate/gate-before-deadline
                               cfg (fn [] @now) (fn [c] (reset! now launch-deadline-ms) (result/ok c)))
                              [:error :code]))))
    (testing "given a deadline passed before the gate runs → :timeout, the gate skipped"
      (reset! now launch-deadline-ms)
      (is (= :timeout (get-in (oci-gate/gate-before-deadline cfg (fn [] @now) (fn [_] (throw (ex-info "ran" {}))))
                              [:error :code]))))))

(deftest ^{:stratum 1} test-a-capsule-gets-the-soonest-of-its-deadline-limit-and-task-timeout
  (let [limit #(:time-limit-ms (oci-gate/with-launch-time-limit % launch-ms))
        due   {:deadline-ms launch-deadline-ms}]
    (testing "given a deadline and no task timeout → the time left at launch, 6 h included"
      (is (= left-at-launch-ms (limit due)))
      (is (= six-hours-ms (limit {:deadline-ms (+ launch-ms six-hours-ms)}))))
    (testing "given a given limit that ends sooner → it is kept, and a nil one is none"
      (is (= sooner-limit-ms (limit (assoc due :time-limit-ms sooner-limit-ms))))
      (is (= left-at-launch-ms (limit (assoc due :time-limit-ms nil)))))
    (testing "given a task timeout sooner than the time left → the task's timeout"
      (is (= short-task-ms (limit (merge (task-timeout short-task-seconds) due)))))
    (testing "given a task timeout later than the time left → the time left"
      (is (= left-at-launch-ms (limit (merge (task-timeout long-task-seconds) due)))))
    (testing "given no deadline → the task's timeout or the given limit, else unchanged, nil included"
      (is (= short-task-ms (limit (task-timeout short-task-seconds))))
      (is (= {:time-limit-ms sooner-limit-ms}
             (oci-gate/with-launch-time-limit {:time-limit-ms sooner-limit-ms} launch-ms)))
      (is (= {:resources {}} (oci-gate/with-launch-time-limit {:resources {}} launch-ms)))
      (is (nil? (oci-gate/with-launch-time-limit nil launch-ms))))))

(deftest ^{:stratum 1} test-an-invalid-task-timeout-launches-nothing
  (testing "given a task timeout that is not a positive whole number of seconds →
            :invalid-capsule-deadline with the catalog text, and the acquire does not run"
    (doseq [seconds invalid-task-seconds]
      (let [ran? (atom false)
            r    (oci-gate/acquire-by-deadline (task-timeout seconds) acquisition-default-ms launch-ms
                                               #(reset! ran? true) (constantly nil))]
        (is (= :invalid-capsule-deadline (get-in r [:error :code])) (pr-str seconds))
        (is (= (messages/t :oci/invalid-timeout) (get-in r [:error :message])) (pr-str seconds))
        (is (false? @ran?) (pr-str seconds))))))

(def ^{:stratum 1} ^:private good-digest-fn (fn [_descriptor _image] valid-digest))

(defn- ^{:stratum 1} acquire-with-bootstrap
  "acquire-environment! on `executor` with the runtime stubbed (the image is
   present and pinned, its ENV empty, the container starts) and bootstrap
   returning `bootstrap-result`."
  [executor env-config bootstrap-result]
  (with-redefs [oci-img/image-exists?          (fn [_ _] true)
                git-helper/launch!             (fn [& _] (result/ok nil))
                oci-img/resolve-image-digest!  (fn [_ _] valid-digest)
                oci-img/image-env              (fn [_ _] {})
                oci-ctr/create-container       (fn [_d container-name & _]
                                                 (result/ok {:container-name container-name}))
                cap-git/bootstrap-workspace!   (fn [& _] bootstrap-result)
                oci-img/container-image-digest (fn [_ _] valid-digest)]
    (proto/acquire-environment! executor "abcd1234efgh" env-config)))

(deftest ^{:stratum 1} nil-digest-fails-closed-test
  (testing "a nil resolved digest (resolution failed) is a hard-stop, not a silent pass"
    (let [r (gate-check-without-image-env rootless-descriptor "img" base-env (fn [_ _] nil))]
      (is (result/err? r))
      (is (= :security-policy-violation (get-in r [:error :code])))
      (is (contains? (err-rules r) :std/runtime-require-image-digest-pin))))
  (testing "for an image given by tag the message names the image and says to
            pull it or give it by digest, since it is never pulled"
    (let [message (get-in (gate-check-without-image-env rootless-descriptor "docker.io/library/alpine:3.19"
                                                        base-env (fn [_ _] nil))
                          [:error :message])]
      (is (= (messages/t :oci/image-not-local {:image "docker.io/library/alpine:3.19"}) message))
      (is (str/includes? message "docker.io/library/alpine:3.19"))
      (is (str/includes? message "never pulled"))
      (is (str/includes? message "@sha256:"))))
  (testing "for a reference that is not plain and fully qualified, which is
            never pulled, the message says to give it in that form or pull
            it by hand"
    (doseq [image [(str "docker://docker.io/library/alpine@" valid-digest)
                   (str "alpine@" valid-digest)
                   (str "docker.io/library/alpine:3@" valid-digest)
                   (str "docker.io:0443/library/alpine@" valid-digest)
                   "alpine:3.25"]]
      (let [message (get-in (gate-check-without-image-env rootless-descriptor image base-env (fn [_ _] nil))
                            [:error :message])]
        (is (= (messages/t :oci/image-ref-not-plain {:image image}) message) image)
        (is (str/includes? message "never pulled"))
        (is (str/includes? message "or pull it yourself")))))
  (testing "for another image given by digest the message says to check the
            digest and registry access, not to pull it or pin it"
    (let [image   (str "docker.io/library/alpine@" valid-digest)
          message (get-in (gate-check-without-image-env rootless-descriptor image base-env (fn [_ _] nil))
                          [:error :message])]
      (is (= (messages/t :oci/pinned-image-not-local {:image image}) message))
      (is (str/includes? message image))
      (is (str/includes? message "registry"))
      (is (not (str/includes? message "Pull it yourself")))))
  (testing "for a task image's catalog reference the message says it is built
            locally and never pulled, and to rebuild it, not to pull it"
    (let [catalog (:image (val (first oci-img/task-runner-images)))
          message (get-in (gate-check-without-image-env rootless-descriptor catalog base-env (fn [_ _] nil))
                          [:error :message])]
      (is (= (messages/t :oci/task-image-not-local {:image catalog}) message))
      (is (str/includes? message catalog))
      (is (str/includes? message "never pulled"))
      (is (str/includes? message "Rebuild"))
      (is (not (str/includes? message "Pull it yourself")))))
  (testing "for another tag or a digest in a task image's repository, which a
            rebuild does not make, the message names the catalog reference to
            use and does not say to rebuild or pull"
    (let [catalog    (:image (val (first oci-img/task-runner-images)))
          repository (oci-img/image-repository catalog)]
      (doseq [image [(str repository ":other") (str repository "@" valid-digest)]]
        (let [message (get-in (gate-check-without-image-env rootless-descriptor image base-env (fn [_ _] nil))
                              [:error :message])]
          (is (= (messages/t :oci/task-repository-ref-not-local {:image image :catalog catalog}) message) image)
          (is (str/includes? message image))
          (is (str/includes? message (str "catalog reference " catalog)))
          (is (str/includes? message "never pulled"))
          (is (not (str/includes? message "Rebuild")))
          (is (not (str/includes? message "Pull it yourself"))))))))

(deftest ^{:stratum 1} unpinned-digest-hard-stops-test
  (testing "a tag / non-sha256 digest is a hard-stop"
    (let [r (gate-check-without-image-env rootless-descriptor "img" base-env (fn [_ _] "latest"))]
      (is (result/err? r))
      (is (contains? (err-rules r) :std/runtime-require-image-digest-pin)))))

(deftest ^{:stratum 1} build-launch-plan-defaults-test
  (testing "a minimal env-config yields the untrusted keep-alive plan with no
            invented optional fields"
    (let [plan (oci-gate/build-launch-plan valid-digest {:workdir "/workspace"})]
      (is (= {:image-digest valid-digest
              :command      ["sleep" "infinity"]
              :mounts       []
              :env          proxy-blanks
              :trust-level  :untrusted}
             plan))
      (is (= {:valid? true} (execution-plan/validate-plan plan))))))

(deftest ^{:stratum 1} test-a-keep-alive-of-part-seconds-sleeps-the-next-whole-second
  (testing "given a limit that is not whole seconds → the next whole second,
            so the capsule never stops before the limit"
    (is (= [sleep-path "2"]
           (:command (oci-gate/build-launch-plan valid-digest
                                                 {:time-limit-ms (inc one-second-ms)}))))
    (is (= [sleep-path "1"]
           (:command (oci-gate/build-launch-plan valid-digest {:time-limit-ms one-second-ms}))))))

(deftest ^{:stratum 1} test-the-keep-alive-ignores-the-tasks-path
  (testing "given an untrusted task whose PATH puts its workspace first → the plan
            keeps that PATH, and its keep-alive is sleep by absolute path"
    (let [plan (oci-gate/build-launch-plan valid-digest {:time-limit-ms one-second-ms
                                                         :env           {"PATH" shadowing-path}})]
      (is (= shadowing-path (get-in plan [:env "PATH"])))
      (is (= [sleep-path "1"] (:command plan))))))

(deftest ^{:stratum 1} test-the-largest-accepted-task-timeout-gets-its-keep-alive
  (testing "given the largest task timeout `invalid-timeout?` accepts, and no deadline
            or limit → a plan whose keep-alive sleeps that many seconds"
    (let [env-config (oci-gate/with-launch-time-limit (task-timeout largest-task-seconds) launch-ms)]
      (is (not (oci-gate/invalid-timeout? env-config)))
      (is (= [sleep-path (str largest-task-seconds)]
             (:command (oci-gate/build-launch-plan valid-digest env-config)))))))

(deftest ^{:stratum 1} build-launch-plan-passes-optional-fields-through-test
  (testing "optional plan fields thread from env-config when present"
    (let [plan (oci-gate/build-launch-plan
                valid-digest
                {:mounts          [{:host-path "/workspace" :container-path "/w" :read-only? false}]
                 :env             {:A "1"}
                 :trust-level     :trusted
                 :time-limit-ms   60000
                 :memory-limit-mb 1024
                 :network-profile :none
                 :secrets-refs    ["ref-1"]})]
      (is (= :trusted (:trust-level plan)))
      (is (= 60000 (:time-limit-ms plan)))
      (is (= [sleep-path "60"] (:command plan))
          "the time limit bounds the keep-alive, so the capsule stops itself (N11 §2.2)")
      (is (= 1024 (:memory-limit-mb plan)))
      (is (= :none (:network-profile plan)))
      (is (= ["ref-1"] (:secrets-refs plan)))
      (is (= {"A" "1"} (:env plan))
          "env keys normalize to the schema's string->string shape")
      (is (= {"PORT" "8080" "DEBUG" "true"}
             (:env (oci-gate/build-launch-plan valid-digest
                                               {:env {:PORT 8080 :DEBUG true}
                                                :trust-level :trusted})))
          "non-string env values stringify to their wire form")
      (is (= [{:host-path "/workspace" :container-path "/w" :read-only? false}]
             (:mounts plan)))
      (is (= {:valid? true} (execution-plan/validate-plan plan))
          "a fully-threaded launch plan conforms to ExecutionPlanSchema"))))

(deftest ^{:stratum 1} build-launch-plan-drops-secrets-for-untrusted-test
  (testing "an :untrusted plan (the default) launches without secret-named
            env such as GH_TOKEN, so no process in the capsule inherits it,
            but keeps the agent's ANTHROPIC_API_KEY (N11 §8.1); :trusted
            keeps everything"
    (let [env {:GH_TOKEN "t" :ANTHROPIC_API_KEY "k" :LANG "C.UTF-8"}]
      (is (= {"ANTHROPIC_API_KEY" "k" "LANG" "C.UTF-8"}
             (set-env (oci-gate/build-launch-plan valid-digest {:env env}))))
      (is (= {"GH_TOKEN" "t" "ANTHROPIC_API_KEY" "k" "LANG" "C.UTF-8"}
             (:env (oci-gate/build-launch-plan valid-digest
                                               {:env env :trust-level :trusted})))))))

(deftest ^{:stratum 1} build-launch-plan-keeps-agent-backend-credentials-test
  (testing "an :untrusted plan keeps the credential the agent backend reads,
            named by :agent-backend or else the configured [:llm :backend]"
    (let [env {:OPENAI_API_KEY "o" :CURSOR_API_KEY "c" :GH_TOKEN "t"}]
      (is (= {"OPENAI_API_KEY" "o"}
             (set-env (oci-gate/build-launch-plan valid-digest {:env env :agent-backend :codex}))))
      (with-redefs [config/load-merged-config (constantly {:llm {:backend :cursor}})]
        (is (= {"CURSOR_API_KEY" "c"}
               (set-env (oci-gate/build-launch-plan valid-digest {:env env})))))))
  (testing "an OAuth-only :claude agent keeps its CLAUDE_CODE_OAUTH_TOKEN"
    (is (= {"CLAUDE_CODE_OAUTH_TOKEN" "a"}
           (set-env (oci-gate/build-launch-plan valid-digest
                                                {:env {:CLAUDE_CODE_OAUTH_TOKEN "a" :GH_TOKEN "t"}
                                                 :agent-backend :claude}))))))

(deftest ^{:stratum 1} build-launch-plan-allows-only-listed-env-for-untrusted-test
  (testing "an :untrusted plan keeps a shell's basics, LC_*, CLAUDE_CODE_*
            knobs and :env-passthrough names, and drops every other name,
            such as AUTHORIZATION, PASSPHRASE or, for an agent that does not
            read it, CLAUDE_CODE_OAUTH_TOKEN"
    (is (= {"PATH" "/bin" "LC_ALL" "C" "CLAUDE_CODE_MAX_OUTPUT_TOKENS" "8000" "MY_FLAG" "1"}
           (set-env (oci-gate/build-launch-plan
                     valid-digest
                     {:env {"PATH" "/bin" "LC_ALL" "C" "CLAUDE_CODE_MAX_OUTPUT_TOKENS" "8000"
                            "MY_FLAG" "1" "OTHER" "x" "AUTHORIZATION" "Bearer t"
                            "PASSPHRASE" "p" "CLAUDE_CODE_OAUTH_TOKEN" "o"}
                      :env-passthrough [:MY_FLAG]
                      :agent-backend :codex}))))))

(deftest ^{:stratum 1} build-launch-plan-blanks-image-secrets-and-proxies-test
  (testing "an :untrusted plan sets an empty value for each proxy variable it
            does not supply, so Docker cannot add the client's, and for each
            image ENV entry with a secret's name or value or git config, so
            the image's value is overridden; :trusted sets none"
    (let [image-env {"GH_TOKEN" "t" "DB_PASSPHRASE" "p" "DEPLOY_KEY" "k" "GITHUB_PAT" "p"
                     "MYSQL_PWD" "p" "NPM_CONFIG__AUTH" "a"
                     "DATABASE_URL" "postgres://app:s3cret@db:5432/app"
                     "REDIS_URL" "redis://:s3cret@redis:6379/0"
                     "GIT_CONFIG_VALUE_0" "v" "GIT_CONFIG_PARAMETERS" "p"
                     "ANTHROPIC_API_KEY" "k" "JAVA_HOME" "/opt/java"
                     "CLAUDE_CODE_MAX_OUTPUT_TOKENS" "8000" "DBPASSWORD" "hunter2"}
          plan      (oci-gate/build-launch-plan valid-digest
                                                {:env {"HTTPS_PROXY" "http://proxy:3128"}}
                                                image-env)]
      (is (= (merge proxy-blanks
                    {"HTTPS_PROXY" "http://proxy:3128"}
                    (zipmap ["GH_TOKEN" "DB_PASSPHRASE" "DEPLOY_KEY" "GITHUB_PAT" "MYSQL_PWD"
                             "NPM_CONFIG__AUTH" "DATABASE_URL" "REDIS_URL" "GIT_CONFIG_VALUE_0"
                             "GIT_CONFIG_PARAMETERS" "DBPASSWORD"]
                            (repeat "")))
             (:env plan)))
      (is (= {:valid? true} (execution-plan/validate-plan plan)))
      (is (= {} (:env (oci-gate/build-launch-plan valid-digest {:trust-level :trusted}
                                                  image-env)))))))

(deftest ^{:stratum 1} build-launch-plan-treats-unknown-trust-as-untrusted-test
  (testing "a nil or unknown :trust-level launches as :untrusted: secrets
            are dropped and the plan records :untrusted"
    (doseq [trust-level [nil :unknown "trusted"]]
      (let [plan (oci-gate/build-launch-plan valid-digest {:env {:GH_TOKEN "t"}
                                                           :trust-level trust-level})]
        (is (= {} (set-env plan)) (str "trust level " (pr-str trust-level)))
        (is (= :untrusted (:trust-level plan)))
        (is (= {:valid? true} (execution-plan/validate-plan plan)))))))

(deftest ^{:stratum 1} acquire-removes-container-when-bootstrap-fails-test
  (testing "a container whose workspace bootstrap failed is removed, since
            the caller gets no environment id to release it with"
    (let [removed  (atom [])
          executor (oci-cli/map->OciCliExecutor
                    {:descriptor {:runtime/kind :docker :runtime/capabilities #{:rootless}}
                     :image      "task-runner:latest"})]
      (with-redefs [oci-img/image-exists?         (fn [_ _] true)
                    git-helper/launch!            (fn [& _] (result/ok nil))
                    oci-img/resolve-image-digest! (fn [_ _] valid-digest)
                    oci-img/image-env             (fn [_ _] {})
                    oci-ctr/create-container      (fn [_d container-name & _]
                                                    (result/ok {:container-name container-name}))
                    cap-git/bootstrap-workspace!  (fn [& _] (result/err :container-command-failed "no branch"))
                    oci-ctr/remove-container      (fn [_d id] (swap! removed conj id) (result/ok {}))]
        (is (result/err? (proto/acquire-environment! executor "abcd1234efgh"
                                                     {:repo-url "https://github.com/o/r.git"})))
        (is (= ["miniforge-task-abcd1234"] @removed))))))

(deftest ^{:stratum 1} acquire-removes-container-when-bootstrap-throws-test
  (testing "a bootstrap that throws (a failed env-file write), or a record
            step after it that throws, still removes the container, and
            acquire returns :acquire-failed"
    (doseq [[bootstrap digest]
            [[(fn [& _] (throw (java.io.IOException. "No space left on device"))) (fn [_ _] nil)]
             [(fn [& _] (result/ok {:base-branch "main"})) (fn [_ _] (throw (RuntimeException. "inspect")))]]]
      (let [removed  (atom [])
            executor (oci-cli/map->OciCliExecutor
                      {:descriptor {:runtime/kind :docker :runtime/capabilities #{:rootless}}
                       :image      "task-runner:latest"})]
        (with-redefs [oci-img/image-exists?          (fn [_ _] true)
                      git-helper/launch!             (fn [& _] (result/ok nil))
                      oci-img/resolve-image-digest!  (fn [_ _] valid-digest)
                      oci-img/image-env              (fn [_ _] {})
                      oci-img/container-image-digest digest
                      oci-ctr/create-container       (fn [_d container-name & _]
                                                       (result/ok {:container-name container-name}))
                      cap-git/bootstrap-workspace!   bootstrap
                      oci-ctr/remove-container       (fn [_d id] (swap! removed conj id) (result/ok {}))]
          (is (= :acquire-failed
                 (get-in (proto/acquire-environment! executor "abcd1234efgh"
                                                     {:repo-url "https://github.com/o/r.git"})
                         [:error :code])))
          (is (= ["miniforge-task-abcd1234"] @removed)))))))

(deftest ^{:stratum 1} acquire-releases-container-when-it-finishes-after-the-deadline-test
  (testing "an acquire whose deadline fires during the image-digest read,
            after bootstrap, returns the timeout while its body still builds
            an ok record; the container that record names is released, with
            the interrupt flag clear"
    (let [removed  (promise)
          executor (oci-cli/map->OciCliExecutor
                    {:descriptor {:runtime/kind :docker :runtime/capabilities #{:rootless}}
                     :image      "task-runner:latest"})]
      (with-redefs [oci-img/image-exists?          (fn [_ _] true)
                    git-helper/launch!             (fn [& _] (result/ok nil))
                    oci-img/resolve-image-digest!  (fn [_ _] valid-digest)
                    oci-img/image-env              (fn [_ _] {})
                    oci-ctr/create-container       (fn [_d container-name & _]
                                                     (result/ok {:container-name container-name}))
                    cap-git/bootstrap-workspace!   (fn [& _] (result/ok {:base-branch "main"}))
                    ;; As a runtime call cut short by the interrupt: nil.
                    oci-img/container-image-digest (fn [_ _]
                                                     (try (Thread/sleep 5000) (catch InterruptedException _))
                                                     nil)
                    oci-ctr/stop-container         (fn [& _] {:exit 0})
                    oci-ctr/remove-container       (fn [_d id]
                                                     (deliver removed [id (.isInterrupted (Thread/currentThread))])
                                                     (result/ok {:released? true}))]
        (is (= :timeout
               (get-in (proto/acquire-environment! executor "abcd1234efgh"
                                                   {:repo-url "https://github.com/o/r.git"
                                                    :acquisition-timeout-ms 100})
                       [:error :code])))
        (is (= ["miniforge-task-abcd1234" false] (deref removed 5000 :not-removed)))))))

(deftest ^{:stratum 1} acquire-removes-container-when-interrupted-test
  (testing "a bootstrap cut short by the acquire timeout, which leaves the
            worker interrupted, still removes its container: removal runs
            with the interrupt flag clear, and the flag is set again after"
    (let [interrupted-in-rm (atom nil)
          executor          (oci-cli/map->OciCliExecutor
                             {:descriptor {:runtime/kind :docker :runtime/capabilities #{:rootless}}
                              :image      "task-runner:latest"})]
      (with-redefs [oci-img/image-exists?         (fn [_ _] true)
                    git-helper/launch!            (fn [& _] (result/ok nil))
                    oci-img/resolve-image-digest! (fn [_ _] valid-digest)
                    oci-ctr/create-container      (fn [_d container-name & _]
                                                    (result/ok {:container-name container-name}))
                    oci-img/image-env             (fn [_ _] {})
                    cap-git/bootstrap-workspace!  (fn [& _] (.interrupt (Thread/currentThread))
                                                    (result/err :container-command-failed "interrupted"))
                    oci-ctr/remove-container      (fn [_d _id]
                                                    (reset! interrupted-in-rm (.isInterrupted (Thread/currentThread)))
                                                    (result/ok {}))]
        ;; :acquisition-timeout-ms 0 runs the body on this thread; the flag
        ;; is read (and cleared) before `is`, which clears it too.
        (let [r    (proto/acquire-environment! executor "abcd1234efgh"
                                               {:repo-url "https://github.com/o/r.git"
                                                :acquisition-timeout-ms 0})
              flag (Thread/interrupted)]
          (is (result/err? r))
          (is (false? @interrupted-in-rm))
          (is (true? flag)))))))

(deftest ^{:stratum 1} build-launch-plan-drops-git-config-tuples-test
  (testing "an :untrusted plan drops a whole GIT_CONFIG_* tuple, whose
            VALUE_n can hold an Authorization header, not just its KEY_n"
    (is (= {"LANG" "C.UTF-8"}
           (set-env (oci-gate/build-launch-plan
                  valid-digest
                  {:env {"GIT_CONFIG_COUNT"   "1"
                         "GIT_CONFIG_KEY_0"   "http.https://github.com/.extraheader"
                         "GIT_CONFIG_VALUE_0" "Authorization: Basic eDp0b2s="
                         "LANG"               "C.UTF-8"}}))))))

(deftest ^{:stratum 1} build-launch-plan-strips-proxy-and-git-c-credentials-test
  (testing "an :untrusted plan keeps proxy addresses without user:password@,
            even with an unencoded @ or leading space, empties one it cannot
            parse, and drops GIT_CONFIG_PARAMETERS, which can carry an
            extraheader"
    (is (= {"HTTPS_PROXY" "http://proxy:3128" "http_proxy" "proxy:8080"
            "ALL_PROXY" "socks5://proxy:1080" "NO_PROXY" "localhost"
            "FTP_PROXY" "http://proxy:21" "https_proxy" "http://proxy:3128"}
           (set-env (oci-gate/build-launch-plan
                  valid-digest
                  {:env {"HTTPS_PROXY" "http://u:pw@proxy:3128"
                         "http_proxy" "u:pw@proxy:8080"
                         "ALL_PROXY" "socks5://proxy:1080"
                         "NO_PROXY" "localhost"
                         "FTP_PROXY" " http://u:pw@proxy:21"
                         "https_proxy" "http://u:p@ss@proxy:3128"
                         "all_proxy" "http://u:p/w@proxy:3128"
                         "GIT_CONFIG_PARAMETERS" "'http.extraheader=Authorization: Basic eDp0b2s='"}}))))))

(deftest ^{:stratum 1} acquire-launches-from-checked-plan-test
  (testing "acquire-environment! creates the container from the gate-checked
            plan: its digest as the image reference, the plan as the
            :execution-plan"
    (let [launched (atom nil)
          executor (oci-cli/map->OciCliExecutor
                    {:config     {}
                     :descriptor {:runtime/kind :docker :runtime/capabilities #{:rootless}}
                     :image      "task-runner:latest"
                     :network    nil})]
      (with-redefs [oci-img/image-exists?          (fn [_ _] true)
                    git-helper/launch!             (fn [& _] (result/ok nil))
                    oci-img/resolve-image-digest!  (fn [_ _] valid-digest)
                    oci-img/image-env              (fn [_ _] {})
                    oci-ctr/create-container       (fn [_d container-name image _workdir
                                                        _env _resources _network
                                                        & {:keys [execution-plan]}]
                                                     (reset! launched {:image image
                                                                       :plan  execution-plan})
                                                     (result/ok {:container-id "c1"
                                                                 :container-name container-name}))
                    oci-img/container-image-digest (fn [_ _] valid-digest)]
        (let [r (proto/acquire-environment! executor "abcd1234efgh" {:workdir "/workspace"})]
          (is (result/ok? r))
          (is (= valid-digest (:image @launched)))
          (is (= valid-digest (get-in @launched [:plan :image-digest])))
          (is (= :untrusted (get-in @launched [:plan :trust-level]))))))))

(deftest ^{:stratum 1} test-a-capsule-sleeps-no-longer-than-the-time-left-at-launch
  ;; The launch's clock is an atom the stubbed pull and ENV read advance, so
  ;; the time they take is set by the test, not slept.
  (let [launched (atom [])
        start    (System/currentTimeMillis)
        clock    (atom start)
        gate     oci-gate/gate-before-deadline
        acquire  (fn [deadline-ms & {:keys [resolve-ms env-ms]}]
                   (reset! clock start)
                   (reset! launched [])
                   (with-redefs [oci-gate/gate-before-deadline
                                 (fn [env-config _now-fn gate-fn] (gate env-config #(deref clock) gate-fn))]
                     (acquire-stubbed (rootless-executor) launched deadline-ms
                                      (fn [] (some->> resolve-ms (swap! clock +)) valid-digest)
                                      (fn [] (some->> env-ms (swap! clock +))))))
        limit    (fn [] (:time-limit-ms (first @launched)))]
    (testing "given a deadline already passed → :timeout, nothing launched"
      (let [r (acquire (dec start))]
        (is (= :timeout (get-in r [:error :code])))
        (is (empty? @launched))))
    (testing "given a deadline ahead → the capsule sleeps the time left at launch"
      (let [r    (acquire (+ start deadline-lead-ms))
            plan (first @launched)]
        (is (result/ok? r))
        (is (= deadline-lead-ms (limit)))
        (is (= [sleep-path (str (quot deadline-lead-ms one-second-ms))] (:command plan)))))
    (testing "given a slow image resolve, as after a pull → the time left after it"
      (is (result/ok? (acquire (+ start deadline-lead-ms) :resolve-ms pull-ms)))
      (is (= (- deadline-lead-ms pull-ms) (limit))))
    (testing "given a slow read of the image's ENV → the time left after it, and
              after both"
      (is (result/ok? (acquire (+ start deadline-lead-ms) :env-ms env-read-ms)))
      (is (= (- deadline-lead-ms env-read-ms) (limit)))
      (is (result/ok? (acquire (+ start deadline-lead-ms) :resolve-ms pull-ms :env-ms env-read-ms)))
      (is (= (- deadline-lead-ms pull-ms env-read-ms) (limit))))
    (testing "given a deadline that passes during the pull or the ENV read → :timeout,
              nothing launched"
      (doseq [delay [{:resolve-ms pull-ms} {:env-ms env-read-ms}]]
        (let [r (apply acquire (+ start near-deadline-ms) (mapcat identity delay))]
          (is (= :timeout (get-in r [:error :code])) (pr-str delay))
          (is (empty? @launched) (pr-str delay)))))))

(deftest ^{:stratum 1} test-an-acquire-ends-at-its-deadline
  (testing "given a deadline sooner than the 120 s acquisition timeout → the
            acquire is bounded by the time left"
    (let [bound (atom nil)]
      (with-redefs [oci-acq/with-acquisition-timeout (fn [timeout-ms _body-fn _abandon!]
                                                       (reset! bound timeout-ms)
                                                       (result/err :timeout "stubbed"))]
        (acquire-stubbed (rootless-executor) (atom []) (+ (System/currentTimeMillis) acquire-deadline-ms)
                         (constantly valid-digest)))
      (is (<= acquire-bound-floor-ms @bound acquire-deadline-ms))))
  (testing "given a step still running at the deadline → it is cancelled then:
            the acquire returns :timeout at once and nothing launches. A step
            that had started is interrupted. The worker may not have
            started it by the deadline, and then it never runs, so the
            interrupt is checked only for a step that started."
    (let [launched (atom [])
          entered  (promise)
          stopped  (promise)
          started  (System/nanoTime)
          r        (acquire-stubbed (rootless-executor) launched (+ (System/currentTimeMillis) imminent-deadline-ms)
                                    (fn []
                                      (deliver entered true)
                                      ;; Blocks until interrupted, as a pull would run on.
                                      (try (deref (promise) stalled-step-ms nil)
                                           (catch InterruptedException e
                                             (deliver stopped true)
                                             (throw e)))
                                      valid-digest))
          took-ms  (quot (- (System/nanoTime) started) 1000000)]
      (is (= :timeout (get-in r [:error :code])))
      (is (< took-ms prompt-return-ms) (str took-ms " ms"))
      (is (or (not (realized? entered)) (true? (deref stopped prompt-return-ms false))))
      (is (empty? @launched))))
  (testing "given the deadline already passed → :timeout, and no step runs"
    (let [r (acquire-stubbed (rootless-executor) (atom []) (dec (System/currentTimeMillis))
                             (fn [] (throw (ex-info "a step ran" {}))))]
      (is (= :timeout (get-in r [:error :code]))))))

(deftest ^{:stratum 1} test-a-capsule-with-a-repository-gets-a-git-helper-released-with-it
  (let [helper   {:container "miniforge-task-abcd1234-git" :network "miniforge-task-abcd1234-git-net" :attempt "a1"}
        executor #(oci-cli/map->OciCliExecutor
                   {:descriptor  {:runtime/kind :docker :runtime/capabilities #{:rootless}}
                    :image       "task-runner:latest"
                    :git-remotes (atom {})
                    :git-helpers (atom {})})
        launched (atom [])
        removed  (atom [])
        ;; As `acquire-with-bootstrap`, with the helper's launch and removal
        ;; recorded rather than stubbed out.
        acquire  (fn [ex env-config bootstrap-result]
                   (with-redefs [oci-img/image-exists?          (fn [_ _] true)
                                 oci-img/resolve-image-digest!  (fn [_ _] valid-digest)
                                 oci-img/image-env              (fn [_ _] {})
                                 oci-ctr/create-container       (fn [_d container-name & _]
                                                                  (result/ok {:container-name container-name}))
                                 cap-git/bootstrap-workspace!   (fn [& _] bootstrap-result)
                                 oci-img/container-image-digest (fn [_ _] valid-digest)
                                 git-helper/launch!             (fn [_ capsule attempt _ _]
                                                                  (swap! launched conj [capsule attempt])
                                                                  (result/ok helper))
                                 git-helper/remove!             (fn [_ h] (swap! removed conj h)
                                                                  (result/ok {:released? true}))]
                     (proto/acquire-environment! ex "abcd1234efgh" env-config)))]
    (testing "given a repository → the helper is launched for the capsule and recorded"
      (let [ex (executor)
            r  (acquire ex {:repo-url "https://github.com/o/r.git"} (result/ok {:base-branch "main"}))]
        (is (result/ok? r))
        (is (= "miniforge-task-abcd1234" (ffirst @launched)))
        (is (string? (second (first @launched))))
        (is (= {"miniforge-task-abcd1234" helper} @(:git-helpers ex)))))
    (testing "given no repository → no helper"
      (reset! launched [])
      (let [ex (executor)]
        (is (result/ok? (acquire ex {} (result/ok {}))))
        (is (empty? @launched))
        (is (= {} @(:git-helpers ex)))))
    (testing "given a bootstrap that fails after the helper started → the helper is removed"
      (reset! removed [])
      (with-redefs [oci-ctr/remove-container (fn [& _] (result/ok {:released? true}))]
        (is (result/err? (acquire (executor) {:repo-url "https://github.com/o/r.git"}
                                  (result/err :container-command-failed "no branch")))))
      (is (= [helper] @removed)))
    (testing "given a release → the helper goes after the capsule, and stays recorded while it is not gone"
      (let [ex      (executor)
            helper? (atom false)]
        (reset! (:git-helpers ex) {"c1" helper})
        (with-redefs [oci-ctr/stop-container   (fn [& _] {:exit 0})
                      oci-ctr/remove-container (fn [& _] (result/ok {:released? true}))
                      git-helper/remove!       (fn [_ h] (is (= helper h))
                                                 (if @helper?
                                                   (result/ok {:released? true})
                                                   (result/err :egress/network-in-use "in use")))]
          (is (= :egress/network-in-use (get-in (proto/release-environment! ex "c1") [:error :code])))
          (is (= {"c1" helper} @(:git-helpers ex)))
          (reset! helper? true)
          (is (result/ok? (proto/release-environment! ex "c1")))
          (is (= {} @(:git-helpers ex))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} acquire-records-git-remote-for-persist-test
  (testing "a bootstrapped acquire records the caller's remote (not one read
            back from the capsule) under the environment id, with the URL
            bootstrap cloned, which stays out of the environment record"
    (let [executor (rootless-executor)
          r        (acquire-with-bootstrap executor
                                           {:workdir "/workspace" :repo-url "git@github.com:o/r.git"}
                                           (result/ok {:base-branch "main"
                                                       :clone-url "git@github.com:o/r.git"}))]
      (is (result/ok? r))
      (is (= {"miniforge-task-abcd1234"
              {:repo-url  "git@github.com:o/r.git"
               :https-url "https://github.com/o/r.git"
               :clone-url "git@github.com:o/r.git"
               :host-kind :github}}
             @(:git-remotes executor)))
      (is (not (contains? (get-in r [:data :metadata]) :clone-url)))))
  (testing "the environment record returned to the caller carries the repo URL
            without the user:password@ it was given"
    (let [r (acquire-with-bootstrap (rootless-executor)
                                    {:workdir "/workspace"
                                     :repo-url "https://bob:s3cret@github.com/o/r.git"}
                                    (result/ok {:base-branch "main"
                                                :clone-url "https://github.com/o/r.git"}))]
      (is (= "https://github.com/o/r.git" (get-in r [:data :repo-url])))
      (is (not (str/includes? (pr-str r) "s3cret"))))))

(deftest ^{:stratum 2} acquire-records-open-egress-test
  (testing "the environment record says whether the capsule's egress is open
            (N11-delta-2 EG.41): no profile, :standard and :full leave it on
            the runtime's default network; :restricted and :none do not"
    (doseq [[profile open?] [[nil true] [:standard true] [:full true] [:restricted false] [:none false]]]
      (let [env-config (cond-> {:workdir "/workspace"} profile (assoc :network-profile profile))
            r (acquire-with-bootstrap (rootless-executor) env-config (result/ok {}))]
        (is (result/ok? r) (str profile))
        (is (= open? (get-in r [:data :metadata :egress/open?])) (str profile))))))

(deftest ^{:stratum 2} clean-launch-passes-test
  (testing "pinned digest, rootless runtime, no mounts -> ok, decision :pass"
    (let [r (gate-check-without-image-env rootless-descriptor "img" base-env good-digest-fn)]
      (is (result/ok? r))
      (is (= :pass (get-in r [:data :security/decision])))
      (is (empty? (get-in r [:data :security/warnings]))))))

(deftest ^{:stratum 2} socket-mount-hard-stops-test
  (testing "a host runtime-socket mount aborts the launch"
    (let [env (assoc base-env :mounts
                     [{:host-path "/var/run/docker.sock" :container-path "/x" :read-only? false}])
          r   (gate-check-without-image-env rootless-descriptor "img" env good-digest-fn)]
      (is (result/err? r))
      (is (contains? (err-rules r) :std/runtime-no-host-docker-socket)))))

(deftest ^{:stratum 2} non-rootless-warns-does-not-block-test
  (testing "OSS default: a non-rootless runtime warns but the launch proceeds"
    (let [r (gate-check-without-image-env rooted-descriptor "img" base-env good-digest-fn)]
      (is (result/ok? r) "rootless is a warning in OSS, not a block")
      (is (= #{:std/runtime-require-rootless}
             (set (map :security/rule (get-in r [:data :security/warnings]))))))))

(deftest ^{:stratum 2} non-allowlisted-mount-reviews-not-blocks-test
  (testing "a host mount outside the workdir allowlist is a review, launch proceeds"
    (let [env (assoc base-env :mounts
                     [{:host-path "/Users/alice" :container-path "/home" :read-only? false}])
          r   (gate-check-without-image-env rootless-descriptor "img" env good-digest-fn)]
      (is (result/ok? r))
      (is (= :review (get-in r [:data :security/decision])))
      (is (= #{:std/runtime-restrict-host-mounts}
             (set (map :security/rule (get-in r [:data :security/review]))))))))

(deftest ^{:stratum 2} workdir-mount-is-allowlisted-test
  (testing "a mount of the sandbox workdir itself is on the allowlist -> no review"
    (let [env (assoc base-env :mounts
                     [{:host-path "/workspace" :container-path "/work" :read-only? false}])
          r   (gate-check-without-image-env rootless-descriptor "img" env good-digest-fn)]
      (is (result/ok? r))
      (is (= :pass (get-in r [:data :security/decision]))))))

(deftest ^{:stratum 2} unreadable-image-env-fails-closed-for-untrusted-test
  (testing "an :untrusted launch whose image ENV cannot be read is refused,
            and the ENV is read from the pinned digest; :trusted needs none"
    (let [seen (atom nil)
          r    (oci-gate/security-gate-check rootless-descriptor "img" base-env good-digest-fn
                                             (fn [_ ref] (reset! seen ref) nil))]
      (is (= :security-policy-violation (get-in r [:error :code])))
      (is (= valid-digest @seen)))
    (is (result/ok? (oci-gate/security-gate-check rootless-descriptor "img"
                                                  (assoc base-env :trust-level :trusted)
                                                  good-digest-fn (constantly nil))))))

(deftest ^{:stratum 2} gate-ok-carries-launch-plan-test
  (testing "a passing gate returns the checked launch plan for the launch to use"
    (let [r    (gate-check-without-image-env rootless-descriptor "img" base-env good-digest-fn)
          plan (get-in r [:data :launch-plan])]
      (is (result/ok? r))
      (is (= valid-digest (:image-digest plan)))
      (is (= :untrusted (:trust-level plan)))
      (is (= ["sleep" "infinity"] (:command plan))))))

(deftest ^{:stratum 2} non-identifier-env-name-hard-stops-test
  (testing "an env name such as * or GH_*, which Podman's `-e NAME` reads as
            a pattern over its own environment, stops the launch, as does
            DOCKER_CUSTOM_HEADERS, which would go inline on argv"
    (doseq [n ["*" "GH_*" "A B" "DOCKER_CUSTOM_HEADERS"]]
      (let [env (assoc base-env :env {n "x"} :trust-level :trusted)
            r   (gate-check-without-image-env rootless-descriptor "img" env good-digest-fn)]
        (is (= :security-policy-violation (get-in r [:error :code])) (pr-str n))
        (is (str/includes? (get-in r [:error :message]) (pr-str n)))))
    (is (result/ok? (gate-check-without-image-env
                     rootless-descriptor "img"
                     (assoc base-env :env {"_A1" "x"} :trust-level :trusted) good-digest-fn)))))
