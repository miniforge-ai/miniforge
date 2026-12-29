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
(ns ai.miniforge.release-executor.github-token-scope-test
  "A release sets its GitHub token for gh and the push only when origin's
   host and every remote URL of the checkout are on github.com, runs gh
   with GH_REPO cleared, and checks gh's login for origin's host alone
   (`core/step-scope-github-token`, `core/step-check-gh-auth`)."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.release-executor.core :as core]
   [ai.miniforge.release-executor.git :as git]
   [ai.miniforge.release-executor.messages :as msg]
   [ai.miniforge.release-executor.pipeline :as pipeline]
   [ai.miniforge.release-executor.publication :as publication]
   [ai.miniforge.release-executor.push-auth :as push-auth]
   [ai.miniforge.release-executor.shell :as shell]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private token "tok-4242")

(def ^{:stratum 0} ^:private refused
  "A refused token, as the release phase hands one to the executor."
  (anomaly/anomaly :invalid-input "The GitHub token from :execution/opts is not a non-blank string"
                   {:type :release/invalid-token :token/source :execution/opts}))

(def ^{:stratum 0} ^:private ghes-host
  "A GitHub Enterprise Server host."
  "ghes.example.com")

(def ^{:stratum 0} ^:private ghes-origin
  "An origin on `ghes-host`."
  "https://ghes.example.com/o/r.git")

(def ^{:stratum 0} ^:private github-origin
  "An origin on github.com."
  "https://github.com/o/r.git")

(def ^{:stratum 0} ^:private tenant-url
  "A repository on a *.ghe.com tenant, a host gh sends GH_TOKEN to."
  "https://tenant.ghe.com/o/r.git")

(def ^{:stratum 0} ^:private origin-listing
  "`git remote -v` output, as a format of origin's fetch and push URLs."
  "origin\t%s (fetch)\norigin\t%s (push)\n")

(def ^{:stratum 0} ^:private stop-exits
  "Exit codes `sandbox/exec!` reads as a command stopped at its deadline
   (coreutils timeout(1)'s) and as an interrupted one."
  [124 130])

(def ^{:stratum 0} ^:private withheld-env
  "The env a host-mode gh call runs with once the release withheld its
   token: GH_TOKEN and GITHUB_TOKEN blank, GH_REPO cleared."
  {"GH_REPO" "" "GH_TOKEN" "" "GITHUB_TOKEN" ""})

(def ^{:stratum 0} ^:private no-login-exit
  "gh auth status's exit code when the host has no login."
  1)

(defn- ^{:stratum 0} listing
  "`git remote -v` output for REMOTES, each [name fetch-url push-url]."
  [& remotes]
  (apply str (for [[remote fetch push] remotes]
               (str remote "\t" fetch " (fetch)\n" remote "\t" push " (push)\n"))))

(defn- ^{:stratum 0} call-opts
  "The opts of the first command among CALLS that is COMMAND."
  [calls command]
  (some (fn [[c opts]] (when (= command c) opts)) calls))

(defn- ^{:stratum 0} step-order
  "The steps RUN-RELEASE reaches before its first failure, in order: the
   input check, the token scope, the gh check and the prepared check are
   recorded, and the last two fail the release, so no later step runs git
   or gh. A step reached after the failure passes it on, as the real ones
   do."
  [run-release]
  (let [seen (atom [])
        step (fn [k after] (fn [state]
                             (if (core/failed? state)
                               state
                               (do (swap! seen conj k) (after state k)))))
        pass (fn [k] (step k (fn [state _] state)))
        stop (fn [k] (step k (fn [state k] (core/fail state k (name k)))))]
    (with-redefs [core/step-validate-inputs    (pass :validate)
                  core/step-scope-github-token (pass :scope)
                  core/step-check-gh-auth      (stop :check)
                  core/step-verify-prepared    (stop :verify)]
      (run-release)
      @seen)))

(defn- ^{:stratum 0} auth-call
  "The `gh auth status` call among CALLS."
  [calls]
  (first (filter #(str/starts-with? (first %) "gh auth status") calls)))

(deftest ^{:stratum 0} test-a-usable-token-is-a-non-blank-string-with-no-nul-cr-or-lf
  (testing "given a token with an inner space, a tab or U+007F → usable; given nil, blank, NUL, CR, LF or not a
            string → not"
    (doseq [t ["ghp_x" "a b" "a\tb" "a\u007fb"]]
      (is (push-auth/usable-token? t) (pr-str t)))
    (doseq [t [nil "" "  " "a\u0000b" "a\rb" "a\nb" false 7]]
      (is (not (push-auth/usable-token? t)) (pr-str t)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} sandbox-release
  "Scope and check a sandbox release whose origin is ORIGIN-URL (nil: no
   origin), with GITHUB-TOKEN, `token` when not given, opening a PR
   unless CREATE-PR? is false. REMOTES is the `git remote -v` output,
   origin's URL for fetch and push when not given; URL-EXIT and
   LISTING-EXIT, when given, the exit codes of the origin read and the
   listing, and URL-ERROR and LISTING-ERROR the executor error codes
   they fail with instead; AUTH-EXIT that of gh's login check. Returns
   the state and each [command opts] the executor ran."
  [origin-url & {:keys [github-token create-pr? remotes url-exit listing-exit url-error listing-error auth-exit]
                 :or {github-token token create-pr? true listing-exit 0 auth-exit 0}}]
  (let [calls   (atom [])
        replies {"git remote get-url origin" {:exit-code (or url-exit (if origin-url 0 2))
                                              :stdout (str origin-url "\n") :stderr ""}
                 "git remote -v"             {:exit-code listing-exit :stderr ""
                                              :stdout (or remotes (format origin-listing origin-url origin-url))}}
        errors  {"git remote get-url origin" url-error "git remote -v" listing-error}
        exec    (reify dag/TaskExecutor
                  (executor-type [_] :mock)
                  (execute! [_ _env-id command opts]
                    (swap! calls conj [(str command) opts])
                    (if-let [code (get errors (str command))]
                      (dag/err code (name code))
                      (dag/ok (get replies (str command) {:exit-code auth-exit :stdout "Logged in" :stderr ""})))))
        state (-> {:executor exec :environment-id "env" :worktree-path "/tmp/wt"
                   :create-pr? create-pr? :github-token github-token}
                  core/step-validate-inputs
                  core/step-scope-github-token
                  core/step-check-gh-auth)]
    [state @calls]))

(defn- ^{:stratum 1} host-release
  "Scope and check a host release whose origin is ORIGIN-URL (nil: no
   origin), with GITHUB-TOKEN, `token` when not given, opening a PR
   unless CREATE-PR? is false. URL-READ and LISTING-READ, when given, are
   the results of reading origin's URL and `git remote -v`; REMOTES the
   listing's output, origin's URL for fetch and push when not given;
   AUTH-EXIT gh's login check's exit code. Returns the state, the
   [argv opts] `gh auth status` ran with, and the timeout of each read."
  [origin-url & {:keys [github-token url-read listing-read remotes create-pr? auth-exit]
                 :or {github-token token create-pr? true auth-exit 0}}]
  (let [seen    (atom nil)
        reads   (atom [])
        url-r   (or url-read (if origin-url
                               {:success? true :output origin-url}
                               {:success? false :output "" :error "No such remote"}))
        list-r  (or listing-read
                    {:success? true :output (or remotes (format origin-listing origin-url origin-url))})]
    (with-redefs [git/bounded-exec! (fn [_ argv timeout-ms]
                                      (swap! reads conj timeout-ms)
                                      (if (= ["git" "remote" "-v"] argv) list-r url-r))
                  fs/which          (constantly "/usr/bin/gh")
                  shell/run-bounded (fn [argv opts]
                                      (reset! seen [argv opts])
                                      {:exit auth-exit :out "Logged in" :err ""})]
      (let [state (-> {:worktree-path "/tmp/wt" :create-pr? create-pr? :github-token github-token}
                      core/step-validate-inputs
                      core/step-scope-github-token
                      core/step-check-gh-auth)]
        [state @seen @reads]))))

(deftest ^{:stratum 1} test-each-release-pipeline-scopes-the-token-after-checking-its-inputs
  (testing "given each release entry point → the token is scoped right after the
            input check, before the gh check or the prepared check"
    (doseq [[entry run-release next-step]
            [[#'core/prepare-release #(core/prepare-release {} {} {}) :check]
             [#'pipeline/execute-release-phase #(pipeline/execute-release-phase {} {} {}) :check]
             [#'pipeline/publish-release #(pipeline/publish-release {} {}) :verify]
             [#'publication/publish-committed-release #(publication/publish-committed-release {} {}) :verify]]]
      (is (= [:validate :scope next-step] (step-order run-release)) (pr-str entry)))))

(deftest ^{:stratum 1} test-a-command-carrying-the-token-clears-gh-repo
  (testing "given a token → the sandbox's opts carry it with GH_REPO set empty"
    (is (= {:env {"GH_TOKEN" token "GH_REPO" ""}} (core/gh-exec-opts {:github-token token}))))
  (testing "given an ambient GH_REPO naming another host → a host command run
            with the token sees GH_REPO empty, which gh reads as unset"
    (with-redefs [shell/parent-env (constantly {"PATH" (System/getenv "PATH")
                                                "GH_REPO" "tenant.ghe.com/o/r"})]
      (is (= "[]" (:out (shell/run-bounded ["sh" "-c" "printf '[%s]' \"$GH_REPO\""]
                                           (#'git/gh-shell-opts nil token))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-github-com-origin-keeps-the-token
  (testing "given an scp-like origin on github.com, with or without a user, or an
            https or ssh one, and no pushurl, so git lists the fetch URL for
            push → the token, and gh's login checked for github.com with it and
            GH_REPO cleared"
    (doseq [url ["git@github.com:o/r.git" "github.com:o/r.git" "https://github.com/o/r.git"
                 "ssh://git@GitHub.com/o/r.git"]]
      (let [[state calls] (sandbox-release url)
            [command opts] (auth-call calls)]
        (is (= token (:github-token state)) url)
        (is (= "github.com" (:pr-host state)) url)
        (is (= "gh auth status --hostname github.com" command) url)
        (is (= {"GH_TOKEN" token "GH_REPO" ""} (:env opts)) url))
      (let [[state [argv opts]] (host-release url)]
        (is (= token (:github-token state)) url)
        (is (= ["gh" "auth" "status" "--hostname" "github.com"] argv) url)
        (is (= {"GH_TOKEN" token "GH_REPO" ""} (:extra-env opts)) url)))))

(deftest ^{:stratum 2} test-a-ghe-com-origin-gets-no-token
  (testing "given an origin on a *.ghe.com tenant → no token, and gh's own login
            for that host checked"
    (let [[state calls] (sandbox-release "https://tenant.ghe.com/o/r.git")
          [command opts] (auth-call calls)]
      (is (nil? (:github-token state)))
      (is (= "tenant.ghe.com" (:pr-host state)))
      (is (= "gh auth status --hostname tenant.ghe.com" command))
      (is (nil? (get-in opts [:env "GH_TOKEN"]))))
    (let [[state [argv opts]] (host-release tenant-url)]
      (is (nil? (:github-token state)))
      (is (= ["gh" "auth" "status" "--hostname" "tenant.ghe.com"] argv))
      (is (= withheld-env (:extra-env opts))))))

(deftest ^{:stratum 2} test-a-ghes-origin-gets-no-token-and-its-enterprise-token-is-untouched
  (testing "given a GitHub Enterprise Server origin → no token, gh checked for that
            host, with GH_TOKEN and GITHUB_TOKEN blank and GH_REPO cleared, so the
            GH_ENTERPRISE_TOKEN gh reads there is neither set nor removed"
    (let [[state [argv opts]] (host-release ghes-origin)]
      (is (nil? (:github-token state)))
      (is (= ["gh" "auth" "status" "--hostname" "ghes.example.com"] argv))
      (is (= withheld-env (:extra-env opts))))
    (let [[_ calls] (sandbox-release ghes-origin)
          [command opts] (auth-call calls)]
      (is (= "gh auth status --hostname ghes.example.com" command))
      (is (= {} (select-keys (:env opts) ["GH_TOKEN" "GH_ENTERPRISE_TOKEN"]))))))

(deftest ^{:stratum 2} test-an-origin-with-no-host-gets-no-token
  (testing "given no origin, a local path, a Windows drive path, file://, https
            on another port, a host a DNS name cannot be, an https URL whose
            ?, # or \\ comes before an @github.com, or a remote-helper address
            → on the host and in the sandbox the release fails, as origin names no
            repository for gh, before gh runs; with no PR to open, the sandbox
            gets no token and no :pr-host, and gh's login is not checked"
    (doseq [url [nil "/srv/repo.git" "C:/srv/repo.git" "file:///srv/repo.git"
                 "https://github.com:8443/o/r.git" "git@github.com;x:o/r.git"
                 "https://tenant.ghe.com?x=@github.com/o/r.git" "https://tenant.ghe.com#@github.com/o/r.git"
                 "https://tenant.ghe.com\\@github.com/o/r.git"
                 "github.com::tenant.ghe.com/o/r.git" "github.com::https://tenant.ghe.com/o/r.git"]]
      (let [[state calls] (sandbox-release url)]
        (is (= :pr-repository-unknown (get-in state [:failure :type])) (pr-str url))
        (is (nil? (auth-call calls)) (pr-str url)))
      (let [[state calls] (sandbox-release url :create-pr? false)]
        (is (nil? (:github-token state)) (pr-str url))
        (is (nil? (:pr-host state)) (pr-str url))
        (is (nil? (auth-call calls)) (pr-str url)))
      (let [[state [argv]] (host-release url)]
        (is (= :pr-repository-unknown (get-in state [:failure :type])) (pr-str url))
        (is (nil? argv) (pr-str url))))))

(deftest ^{:stratum 2} test-a-refused-token-fails-the-release-only-for-a-github-com-origin
  (testing "given a refused token and a github.com origin → the release fails with
            its type and text, and gh is not checked"
    (let [[state calls] (sandbox-release "https://github.com/o/r.git" :github-token refused)]
      (is (= {:type :release/invalid-token :message (:anomaly/message refused)} (:failure state)))
      (is (nil? (auth-call calls))))
    (let [[state [argv]] (host-release "git@github.com:o/r.git" :github-token refused)]
      (is (= {:type :release/invalid-token :message (:anomaly/message refused)} (:failure state)))
      (is (nil? argv))))
  (testing "given a refused token and any other origin that names a repository → it
            is dropped, and gh's login for that host checked without it"
    (doseq [url ["https://tenant.ghe.com/o/r.git" "https://ghes.example.com/o/r.git"]]
      (let [[state calls] (sandbox-release url :github-token refused)]
        (is (not (core/failed? state)) (pr-str url))
        (is (nil? (:github-token state)) (pr-str url))
        (is (some? (auth-call calls)) (pr-str url))))
    (doseq [url ["https://tenant.ghe.com/o/r.git" "https://ghes.example.com/o/r.git"]]
      (let [[state [argv opts]] (host-release url :github-token refused)]
        (is (not (core/failed? state)) (pr-str url))
        (is (nil? (:github-token state)) (pr-str url))
        (is (some? argv) (pr-str url))
        (is (= withheld-env (:extra-env opts)) (pr-str url))))))

(deftest ^{:stratum 2} test-an-origin-that-holds-a-percent-sign-fails-the-release
  (testing "given an origin with %2D in its path (https, ssh:// or scp-style), or a % in its host or userinfo →
            the release fails as :origin-percent-encoded, with the message saying to set origin without
            percent-encoding, on the host and in the sandbox, and gh does not run"
    (doseq [url ["https://github.com/team/my%2Drepo.git" "ssh://git@github.com/team/my%2Drepo.git"
                 "git@github.com:team/my%2Drepo.git" "https://git%68ub.com/team/r.git"
                 "https://x-access%3Atoken@github.com/team/r.git"]]
      (let [[state calls] (sandbox-release url)]
        (is (= {:type :origin-percent-encoded :message (msg/t :scope/origin-percent-encoded)} (:failure state)) url)
        (is (str/includes? (get-in state [:failure :message]) "without percent-encoding") url)
        (is (nil? (auth-call calls)) url))
      (let [[state [argv]] (host-release url)]
        (is (= :origin-percent-encoded (get-in state [:failure :type])) url)
        (is (nil? argv) url))))
  (testing "given the same origin written without percent-encoding → the release goes on with the token"
    (let [[state] (host-release "https://github.com/team/my-repo.git")]
      (is (not (core/failed? state)))
      (is (= token (:github-token state)))
      (is (= "github.com/team/my-repo" (:pr-repository state))))))

(deftest ^{:stratum 2} test-a-token-the-release-cannot-set-fails-only-where-it-would-be-kept
  (testing "given a github.com origin and a token that is blank, holds a NUL, CR or LF, or is not a string → the
            release fails as :release/invalid-token with a message that names no value, and gh does not run"
    (doseq [bad ["" "  " "a\u0000b" "a\rb" "a\nb" false 7]]
      (let [[state calls] (sandbox-release github-origin :github-token bad)]
        (is (= {:type :release/invalid-token :message (msg/t :scope/token-unusable)} (:failure state)) (pr-str bad))
        (is (nil? (auth-call calls)) (pr-str bad)))
      (let [[state [argv]] (host-release github-origin :github-token bad)]
        (is (= {:type :release/invalid-token :message (msg/t :scope/token-unusable)} (:failure state)) (pr-str bad))
        (is (nil? argv) (pr-str bad)))))
  (testing "given no token → no token and no refusal"
    (let [[state [argv]] (host-release github-origin :github-token nil)]
      (is (not (core/failed? state)))
      (is (nil? (:github-token state)))
      (is (some? argv))))
  (testing "given a token with a NUL and an origin off github.com → it is dropped, not refused"
    (let [[state calls] (sandbox-release "https://tenant.ghe.com/o/r.git" :github-token "a\u0000b")]
      (is (not (core/failed? state)))
      (is (nil? (:github-token state)))
      (is (some? (auth-call calls))))))

(deftest ^{:stratum 2} test-a-token-anomaly-with-no-type-of-its-own-fails-with-the-anomaly-s-type
  (testing "given a token anomaly whose data has no :type and a github.com origin →
            the release fails with the anomaly's own type and its text"
    (let [busy (anomaly/anomaly :unavailable "The token source is busy" {})]
      (let [[state] (sandbox-release github-origin :github-token busy)]
        (is (= {:type :unavailable :message "The token source is busy"} (:failure state))))
      (let [[state] (host-release github-origin :github-token busy)]
        (is (= {:type :unavailable :message "The token source is busy"} (:failure state)))))))

(deftest ^{:stratum 2} test-a-pr-release-with-no-token-checks-its-origins-login
  (testing "given a PR to open, no token and a GitHub Enterprise Server origin →
            origin's URL is read, and gh's login is checked for that host alone"
    (let [[state calls] (sandbox-release ghes-origin :github-token nil)]
      (is (some #(str/includes? (first %) "get-url") calls))
      (is (= ghes-host (:pr-host state)))
      (is (= (str "gh auth status --hostname " ghes-host) (first (auth-call calls)))))
    (let [[state [argv] reads] (host-release ghes-origin :github-token nil)]
      (is (= [git/config-list-timeout-ms] reads))
      (is (= ghes-host (:pr-host state)))
      (is (= ["gh" "auth" "status" "--hostname" ghes-host] argv)))))

(deftest ^{:stratum 2} test-a-release-with-no-token-and-no-pr-reads-origin-only-on-the-host
  (testing "given a sandbox release with no token and no PR to open → origin's URL
            is not read, and no :pr-host is set"
    (let [[state calls] (sandbox-release ghes-origin :github-token nil :create-pr? false)]
      (is (not-any? #(str/includes? (first %) "get-url") calls))
      (is (not (contains? state :pr-host)))
      (is (not (:github-token-withheld? state)))))
  (testing "given a host release with no token and no PR to open → origin's URL is
            read, no :pr-host is set, and the state is marked for its host"
    (let [[state _ reads] (host-release ghes-origin :github-token nil :create-pr? false)]
      (is (= [git/config-list-timeout-ms] reads))
      (is (not (contains? state :pr-host)))
      (is (= push-auth/withheld (core/host-token state))))))

(deftest ^{:stratum 2} test-a-token-with-no-pr-is-still-scoped-to-its-origin
  (testing "given a token, no PR to open and a GitHub Enterprise Server origin →
            origin's URL is read and the token is dropped"
    (let [[state calls] (sandbox-release ghes-origin :create-pr? false)]
      (is (some #(str/includes? (first %) "get-url") calls))
      (is (= ghes-host (:pr-host state)))
      (is (nil? (:github-token state))))
    (let [[state _ reads] (host-release ghes-origin :create-pr? false)]
      (is (= [git/config-list-timeout-ms] reads))
      (is (= ghes-host (:pr-host state)))
      (is (nil? (:github-token state))))))

(deftest ^{:stratum 2} test-a-stopped-origin-read-fails-the-release
  (testing "given a host read of origin's URL stopped at its deadline or interrupted →
            the release fails with the read's error, and gh is not checked"
    (doseq [stop [:timed-out? :interrupted?]]
      (let [[state [argv] reads] (host-release "https://github.com/o/r.git"
                                               :url-read {:success? false :output "" :error (name stop) stop true})]
        (is (= [git/config-list-timeout-ms] reads) (pr-str stop))
        (is (= {:type :origin-read-stopped :message (name stop)} (:failure state)) (pr-str stop))
        (is (nil? argv) (pr-str stop))))))

(deftest ^{:stratum 2} test-a-fork-checkout-on-github-com-keeps-the-token
  (testing "given origin and upstream both on github.com → the token is kept, so
            gh can open the PR on whichever it picks, and the listing is read
            with the bound"
    (let [remotes (listing ["origin" github-origin github-origin]
                           ["upstream" "git@github.com:up/r.git" "git@github.com:up/r.git"])
          [state calls] (sandbox-release github-origin :remotes remotes)
          [state-h _ reads] (host-release github-origin :remotes remotes)]
      (is (= token (:github-token state)))
      (is (= git/config-list-timeout-ms (:timeout-ms (call-opts calls "git remote -v"))))
      (is (= token (:github-token state-h)))
      (is (= [git/config-list-timeout-ms git/config-list-timeout-ms] reads)))))

(deftest ^{:stratum 2} test-a-remote-on-another-host-drops-the-token
  (testing "given a github.com origin and another remote on a *.ghe.com tenant,
            on a GitHub Enterprise Server host, at a local path, or a
            remote-helper address → no token, and gh's github.com login checked
            without it"
    (doseq [other [tenant-url ghes-origin "/srv/mirror.git" "github.com::tenant.ghe.com/o/r.git"]]
      (let [remotes (listing ["origin" github-origin github-origin] ["upstream" other other])
            [state calls] (sandbox-release github-origin :remotes remotes)
            [command opts] (auth-call calls)
            [state-h [argv opts-h]] (host-release github-origin :remotes remotes)]
        (is (nil? (:github-token state)) other)
        (is (= "github.com" (:pr-host state)) other)
        (is (= "gh auth status --hostname github.com" command) other)
        (is (nil? (get-in opts [:env "GH_TOKEN"])) other)
        (is (nil? (:github-token state-h)) other)
        (is (= ["gh" "auth" "status" "--hostname" "github.com"] argv) other)
        (is (= withheld-env (:extra-env opts-h)) other)))))

(deftest ^{:stratum 2} test-a-listing-row-with-whitespace-drops-the-token
  (testing "given a listing whose URL or remote name holds a space or a tab, which gh
            splits on and could read another URL from → no token"
    (doseq [remotes [(str "origin\t" github-origin " (fetch)\norigin\t" github-origin " " tenant-url " (push)\n")
                     (str "origin\t" github-origin " (fetch)\norigin\t" github-origin "\t" tenant-url " (push)\n")
                     (listing ["origin" github-origin github-origin] ["up stream" github-origin github-origin])]]
      (is (nil? (:github-token (first (sandbox-release github-origin :remotes remotes)))) (pr-str remotes))
      (is (nil? (:github-token (first (host-release github-origin :remotes remotes)))) (pr-str remotes)))))

(deftest ^{:stratum 2} test-a-stopped-read-that-wrote-no-error-names-the-command
  (testing "given a sandbox read of origin's URL or of the listing stopped at its deadline or
            interrupted before it wrote to stderr → the failure names the command and how it stopped"
    (doseq [[read command] [[:url-exit "git remote get-url origin"] [:listing-exit "git remote -v"]]
            [exit k] [[124 :scope/origin-read-timed-out] [130 :scope/origin-read-interrupted]]]
      (let [[state] (sandbox-release github-origin read exit)]
        (is (= {:type :origin-read-stopped :message (msg/t k {:command command})} (:failure state))
            (pr-str read exit))))))

(deftest ^{:stratum 2} test-a-pushurl-on-another-host-drops-the-token
  (testing "given an origin fetching from github.com and pushing to a *.ghe.com
            tenant → no token, so the push cannot carry it there"
    (let [remotes (listing ["origin" github-origin tenant-url])]
      (is (nil? (:github-token (first (sandbox-release github-origin :remotes remotes)))))
      (is (nil? (:github-token (first (host-release github-origin :remotes remotes))))))))

(deftest ^{:stratum 2} test-each-origin-read-is-bounded-and-a-stopped-one-fails-the-release
  (testing "given a sandbox release → origin's URL is read with the bound"
    (let [[_ calls] (sandbox-release github-origin)]
      (is (= git/config-list-timeout-ms (:timeout-ms (call-opts calls "git remote get-url origin"))))))
  (testing "given a sandbox read of origin's URL or of the listing stopped at its
            deadline or interrupted → the release fails, and gh is not checked"
    (doseq [exit stop-exits
            read [:url-exit :listing-exit]]
      (let [[state calls] (sandbox-release github-origin read exit)]
        (is (= :origin-read-stopped (get-in state [:failure :type])) (pr-str read exit))
        (is (nil? (auth-call calls)) (pr-str read exit)))))
  (testing "given a sandbox read of origin's URL or of the listing whose pod lookup
            hit its deadline or was interrupted → the release fails, and gh is
            not checked"
    (doseq [code [:pod-timeout :pod-interrupted]
            read [:url-error :listing-error]]
      (let [[state calls] (sandbox-release github-origin read code)]
        (is (= :origin-read-stopped (get-in state [:failure :type])) (pr-str read code))
        (is (nil? (auth-call calls)) (pr-str read code)))))
  (testing "given a host read of the listing stopped → the release fails, and gh
            is not checked"
    (doseq [stop [:timed-out? :interrupted?]]
      (let [[state [argv]] (host-release github-origin
                                         :listing-read {:success? false :output "" :error (name stop) stop true})]
        (is (= {:type :origin-read-stopped :message (name stop)} (:failure state)) (pr-str stop))
        (is (nil? argv) (pr-str stop))))))

(deftest ^{:stratum 2} test-an-ssh-github-com-origin-checks-github-com-s-login-without-the-token
  (testing "given an origin on ssh.github.com, GitHub's SSH endpoint on port 443 →
            no token, and gh's github.com login checked, where gh keeps it"
    (let [url "ssh://git@ssh.github.com:443/o/r.git"
          [state calls] (sandbox-release url)
          [command opts] (auth-call calls)
          [state-h [argv opts-h]] (host-release url)]
      (is (nil? (:github-token state)))
      (is (= "github.com" (:pr-host state)))
      (is (= "gh auth status --hostname github.com" command))
      (is (nil? (get-in opts [:env "GH_TOKEN"])))
      (is (nil? (:github-token state-h)))
      (is (= ["gh" "auth" "status" "--hostname" "github.com"] argv))
      (is (= withheld-env (:extra-env opts-h))))))

(deftest ^{:stratum 2} test-an-ssh-origin-on-another-host-checks-gh-s-login-for-every-host
  (testing "given an SSH origin on a host other than github.com, which gh reads through
            ssh config, where it can be a Host alias → on the host and in the sandbox
            the release fails, as origin names no repository for gh, with a message
            saying which URL works, before gh runs; with no PR to open, the sandbox
            gets no token and no :pr-host"
    (doseq [url ["git@gh-work:o/r.git" "gh-work:o/r.git" "ssh://git@gh-work/o/r.git"
                 "git@tenant.ghe.com:o/r.git" "ssh://git@ghes.example.com:22/o/r.git"]]
      (let [[state calls]    (sandbox-release url)
            [state-n calls-n] (sandbox-release url :create-pr? false)
            [state-h [argv]] (host-release url)]
        (is (= :pr-repository-unknown (get-in state [:failure :type])) url)
        (is (= (msg/t :scope/origin-repository-unknown) (get-in state [:failure :message])) url)
        (is (not-any? #(str/starts-with? (first %) "gh ") calls) url)
        (is (= [nil nil nil] [(:github-token state-n) (:pr-host state-n) (auth-call calls-n)]) url)
        (is (= :pr-repository-unknown (get-in state-h [:failure :type])) url)
        (is (nil? argv) url)))))

(deftest ^{:stratum 2} test-a-failed-login-check-for-another-host-names-the-host-and-gh-host
  (testing "given gh's login check failing in the sandbox for a GitHub Enterprise Server origin →
            the hint names that host, GH_HOST, and the token variable for ghe.com and for any other host"
    (let [hint (msg/t :gh/auth-login-host-hint {:host ghes-host})]
      (is (every? #(str/includes? hint %) [ghes-host "GH_HOST" "GH_TOKEN" "ghe.com" "GH_ENTERPRISE_TOKEN"]))
      (is (= hint (get-in (first (sandbox-release ghes-origin :auth-exit no-login-exit)) [:failure :hint])))))
  (doseq [[given origin host] [["a GitHub Enterprise Server origin" ghes-origin ghes-host]
                               ["a ghe.com origin" tenant-url "tenant.ghe.com"]]]
    (testing (str "given gh's login check failing on the host for " given " → the hint names the host's stored
                  login and GH_ENTERPRISE_TOKEN, and says gh runs with GH_TOKEN and GITHUB_TOKEN blank")
      (let [hint (msg/t :gh/auth-login-host-hint-on-host {:host host})]
        (is (every? #(str/includes? hint %) [(str "gh auth login --hostname " host) "GH_HOST"
                                             "GH_ENTERPRISE_TOKEN" "blank"]))
        (is (not (str/includes? hint "token in GH_TOKEN")))
        (is (= hint (get-in (first (host-release origin :auth-exit no-login-exit)) [:failure :hint]))))))
  (testing "given it failing for a github.com origin → the plain login hint"
    (is (= (msg/t :gh/auth-login-hint)
           (get-in (first (sandbox-release github-origin :auth-exit no-login-exit)) [:failure :hint])))))

(comment (clojure.test/run-tests 'ai.miniforge.release-executor.github-token-scope-test))
