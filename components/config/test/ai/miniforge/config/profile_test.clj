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
(ns ai.miniforge.config.profile-test
  "Tests for user profile loading and token resolution."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.config.messages :as messages]
   [ai.miniforge.config.profile-settings :as profile-settings]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.config.profile :as profile]))

;------------------------------------------------------------------------------ Layer 0

;; validate-profile tests
(deftest ^{:stratum 0} validate-profile-valid-test
  (testing "Valid profile passes validation"
    (let [p {:tokens {:github "tok-123" :gitlab "tok-456"}
             :identity {:name "Test User" :email "test@example.com"}
             :defaults {:agent :claude-code}}
          result (profile/validate-profile p)]
      (is (:valid? result))
      (is (empty? (:errors result))))))

(deftest ^{:stratum 0} validate-profile-empty-test
  (testing "Empty profile is valid (all fields optional)"
    (let [result (profile/validate-profile {})]
      (is (:valid? result)))))

(deftest ^{:stratum 0} validate-profile-bad-tokens-test
  (testing "Non-map :tokens fails"
    (let [result (profile/validate-profile {:tokens "not-a-map"})]
      (is (not (:valid? result)))
      (is (some #(re-find #":tokens" %) (:errors result))))))

(deftest ^{:stratum 0} test-validate-profile-checks-each-token
  (testing "given a number token → one error naming its key, without the value"
    (let [result (profile/validate-profile {:tokens {:github "tok-ok" :gitlab 4242}})]
      (is (not (:valid? result)))
      (is (= [":tokens :gitlab must be a non-blank string"] (:errors result)))
      (is (not-any? #(str/includes? % "4242") (:errors result)))))
  (testing "given a blank string token → the same one error"
    (let [result (profile/validate-profile {:tokens {:github "tok-ok" :gitlab "   "}})]
      (is (not (:valid? result)))
      (is (= [":tokens :gitlab must be a non-blank string"] (:errors result)))))
  (testing "given non-blank string tokens → the profile is valid"
    (is (:valid? (profile/validate-profile {:tokens {:github "tok-ok"}})))))

(deftest ^{:stratum 0} test-an-invalid-profile-fails-the-load-and-the-token-lookup
  (let [tmp (java.io.File/createTempFile "profile-test" ".edn")]
    (try
      (spit tmp "{:tokens {:github 4242}}")
      (testing "given a profile.edn with a number token → load-profile returns the
                :invalid-input anomaly, with the errors and the path, and no value"
        (let [loaded (profile/load-profile (.getPath tmp))]
          (is (anomaly/anomaly? loaded))
          (is (= :invalid-input (:anomaly/type loaded)))
          (is (= [":tokens :github must be a non-blank string"]
                 (get-in loaded [:anomaly/data :profile/errors])))
          (is (= (.getPath tmp) (get-in loaded [:anomaly/data :profile/path])))
          (is (not (str/includes? (pr-str loaded) "4242")))))
      (finally
        (.delete tmp))))
  (with-redefs [profile/env-value    (constantly nil)
                profile/gh-cli-token (fn [& _] (throw (AssertionError. "no fallback runs past an invalid profile")))]
    (testing "given a passed-in profile with a bad token, for the host asked or
              another → resolve-token returns the anomaly and runs no fallback"
      (let [r (profile/resolve-token :github {:profile {:tokens {:github 4242}}})]
        (is (anomaly/anomaly? r))
        (is (nil? (get-in r [:anomaly/data :profile/path]))))
      (is (anomaly/anomaly? (profile/resolve-token :github {:profile {:tokens {:github "tok" :gitlab ""}}}))))
    (testing "given a valid passed-in profile → its token"
      (is (= "tok" (profile/resolve-token :github {:profile {:tokens {:github "tok"}}}))))))

(deftest ^{:stratum 0} validate-profile-bad-identity-test
  (testing "Non-map :identity fails"
    (let [result (profile/validate-profile {:identity "not-a-map"})]
      (is (not (:valid? result))))))

(deftest ^{:stratum 0} validate-profile-bad-email-test
  (testing "Non-string email fails"
    (let [result (profile/validate-profile {:identity {:email 123}})]
      (is (not (:valid? result))))))

(deftest ^{:stratum 0} test-a-false-identity-or-identity-field-fails-the-profile
  (testing "given :identity false → the not-a-map error"
    (is (= {:valid? false :errors [(messages/t :profile/identity-not-a-map)]}
           (profile/validate-profile {:identity false}))))
  (testing "given :identity's :email or :name false → that field's not-a-string error"
    (doseq [k [:email :name]]
      (is (= {:valid? false :errors [(messages/t :profile/identity-field-not-a-string {:key k})]}
             (profile/validate-profile {:identity {k false}}))
          (str k))))
  (testing "given :identity nil, or its fields nil → valid, as when they are absent"
    (is (:valid? (profile/validate-profile {:identity nil})))
    (is (:valid? (profile/validate-profile {:identity {:email nil :name nil}})))))

;; load-profile tests
(deftest ^{:stratum 0} load-profile-missing-file-test
  (testing "Missing file returns nil"
    (is (nil? (profile/load-profile "/tmp/nonexistent-miniforge-profile.edn")))))

(deftest ^{:stratum 0} load-profile-roundtrip-test
  (testing "Aero reads profile with #env tags"
    (let [tmp (java.io.File/createTempFile "profile-test" ".edn")]
      (try
        (spit tmp "{:tokens {:github \"test-token\"}\n :identity {:name \"Chris\" :email \"c@m.ai\"}}")
        (let [p (profile/load-profile (.getPath tmp))]
          (is (= "test-token" (get-in p [:tokens :github])))
          (is (= "Chris" (get-in p [:identity :name]))))
        (finally
          (.delete tmp))))))

(def ^{:stratum 0} ^:private short-read-ms
  "A read bound short enough for a test to wait it out."
  50)

(def ^{:stratum 0} ^:private shared-read-ms
  "A read bound short enough that two lookups waiting it out in turn
   take well under 100 ms."
  20)

(def ^{:stratum 0} ^:private fifo-read-ms
  "The read bound for the FIFO case: long enough that the refusal, not
   the bound, answers it, and short enough that a read of the FIFO ends."
  1000)

(def ^{:stratum 0} ^:private profile-name "profile.edn")

(defn- ^{:stratum 0} blocked-read
  "A stand-in for the profile read that does not return until RELEASE, a
   promise, is delivered. A test delivers it when it ends, so the read's
   thread ends too."
  [release]
  (fn [_path] @release))

(def ^{:stratum 0} ^:private read-start-ms
  "How long a test waits for a stand-in read's thread to start."
  5000)

(defn- ^{:stratum 0} deaf-read
  "A stand-in for the profile read, counted in READS and delivering
   STARTED, that waits for RELEASE and goes on waiting when interrupted,
   as a read stalled in the filesystem can."
  [reads started release]
  (fn [_path]
    (swap! reads inc)
    (deliver started true)
    (loop []
      (when (= ::interrupted (try @release (catch InterruptedException _ ::interrupted)))
        (recur)))))

(defn- ^{:stratum 0} bound-to
  "load-profile's settings with a read bound of MS."
  [ms]
  (delay {:read-timeout-ms ms}))

(deftest ^{:stratum 0} test-the-shipped-profile-read-bound-is-positive
  (testing "given config/config/profile.edn → a positive :read-timeout-ms"
    (is (pos-int? (:read-timeout-ms @profile-settings/settings)))))

;; resolve-token tests
(deftest ^{:stratum 0} resolve-token-from-profile-test
  (testing "Token resolved from profile when no env override"
    (let [profile {:tokens {:github "profile-gh-token"
                            :gitlab "profile-gl-token"}}]
      ;; Profile token should be returned when no MINIFORGE_GIT_TOKEN env
      ;; (We can't unset env vars in tests, but we can pass profile directly)
      (is (= "profile-gh-token"
             (profile/resolve-token :github {:profile profile})))
      (is (= "profile-gl-token"
             (profile/resolve-token :gitlab {:profile profile}))))))

(deftest ^{:stratum 0} resolve-token-reads-no-profile-when-the-override-is-set-test
  (let [loads (atom 0)
        env   (atom {})]
    (with-redefs [profile/env-value    (fn [name] (get @env name))
                  profile/load-profile (fn [& _] (swap! loads inc) {:tokens {:github "profile-token"}})]
      (testing "MINIFORGE_GIT_TOKEN set: it is the token, and the profile is not read"
        (reset! env {"MINIFORGE_GIT_TOKEN" "override"})
        (is (= "override" (profile/resolve-token :github)))
        (is (zero? @loads)))
      (testing "unset: the profile is read and its token used"
        (reset! env {})
        (is (= "profile-token" (profile/resolve-token :github)))
        (is (= 1 @loads))))))

(deftest ^{:stratum 0} test-a-blank-token-variable-counts-as-unset
  (testing "given blank MINIFORGE_GIT_TOKEN, GH_TOKEN and GITLAB_TOKEN → each is
            passed over: GitHub gets gh's token, GitLab nil"
    (with-redefs [profile/env-value    (fn [name] (get {"MINIFORGE_GIT_TOKEN" "" "GH_TOKEN" "  " "GITLAB_TOKEN" ""} name))
                  profile/load-profile (constantly nil)
                  profile/gh-cli-token (constantly "gh-token")]
      (is (= "gh-token" (profile/resolve-token :github)))
      (is (nil? (profile/resolve-token :gitlab)))))
  (testing "given a non-blank override → it is used, and the profile is not read"
    (with-redefs [profile/env-value    (fn [name] (get {"MINIFORGE_GIT_TOKEN" "override" "GH_TOKEN" "env"} name))
                  profile/load-profile (fn [& _] (throw (AssertionError. "the profile is not read with the override set")))]
      (is (= "override" (profile/resolve-token :github))))))

(deftest ^{:stratum 0} resolve-token-nil-for-unknown-host-test
  (testing "Unknown host kind with no profile returns nil"
    (let [profile {:tokens {}}]
      (is (nil? (profile/resolve-token :custom {:profile profile}))))))

(deftest ^{:stratum 0} resolve-token-profile-nil-test
  (testing "Nil profile with no env vars falls through"
    ;; With empty profile and no matching env var, should return nil for :custom
    (is (nil? (profile/resolve-token :custom {:profile {}})))))

(deftest ^{:stratum 0} gh-cli-token-gives-up-after-its-timeout-test
  (testing "a gh that stalls is killed at the timeout and yields no token,
            rather than blocking the lookup"
    (let [gh-cli-token #'profile/gh-cli-token
          started      (System/currentTimeMillis)]
      (is (= :timeout (gh-cli-token ["sleep" "10"] 200)))
      (is (< (- (System/currentTimeMillis) started) 5000)))))

(deftest ^{:stratum 0} gh-cli-token-bounds-the-stdout-read-test
  (testing "a gh that exits while a child keeps its stdout open cannot hold
            the read past the deadline"
    (let [started (System/currentTimeMillis)]
      (is (= :timeout (#'profile/gh-cli-token ["sh" "-c" "sleep 3 & sleep 0.2; exit 0"] 1000)))
      (is (< (- (System/currentTimeMillis) started) 2500))))
  (testing "a gh that fails is no token at once, without waiting on the
            child holding its stdout"
    (let [started (System/currentTimeMillis)]
      (is (nil? (#'profile/gh-cli-token ["sh" "-c" "sleep 3 & sleep 0.2; exit 1"] 2000)))
      (is (< (- (System/currentTimeMillis) started) 1500)))))

(deftest ^{:stratum 0} gh-cli-token-interrupt-kills-gh-and-keeps-the-flag-test
  (testing "an interrupted lookup kills gh's process tree, returns
            :interrupted and leaves the thread's interrupt flag set"
    (let [pid-file (java.io.File/createTempFile "gh-child" ".pid")
          outcome  (promise)
          worker   (Thread. #(deliver outcome
                                      [(#'profile/gh-cli-token
                                        ["sh" "-c" (str "sleep 30 & echo $! > " pid-file "; wait")]
                                        30000)
                                       (.isInterrupted (Thread/currentThread))]))]
      (.start worker)
      (while (str/blank? (slurp pid-file)) (Thread/sleep 20))
      (.interrupt worker)
      (let [[r flag] (deref outcome 5000 [::hung nil])
            child    (java.lang.ProcessHandle/of (parse-long (str/trim (slurp pid-file))))
            deadline (+ (System/currentTimeMillis) 5000)]
        (while (and (some-> child (.orElse nil) .isAlive)
                    (< (System/currentTimeMillis) deadline))
          (Thread/sleep 50))
        (is (= :interrupted r))
        (is (true? flag))
        (is (not (some-> child (.orElse nil) .isAlive))))
      (.delete pid-file))))

(deftest ^{:stratum 0} gh-cli-token-timeout-kills-the-process-tree-test
  (testing "a child the stalled gh started is killed too, not left orphaned"
    (let [pid-file (java.io.File/createTempFile "gh-child" ".pid")
          _        (#'profile/gh-cli-token
                    ["sh" "-c" (str "sleep 30 & echo $! > " pid-file "; wait")] 500)
          child    (java.lang.ProcessHandle/of (parse-long (str/trim (slurp pid-file))))
          deadline (+ (System/currentTimeMillis) 5000)]
      (while (and (some-> child (.orElse nil) .isAlive)
                  (< (System/currentTimeMillis) deadline))
        (Thread/sleep 50))
      (is (not (some-> child (.orElse nil) .isAlive)))
      (.delete pid-file))))

(deftest ^{:stratum 0} gh-cli-token-reads-the-token-test
  (testing "a gh that answers in time yields its trimmed output"
    (is (= "tok-from-gh" (#'profile/gh-cli-token ["echo" " tok-from-gh "] 5000)))))

(def ^{:stratum 0} ^:private gh-answer-ms
  "Time a stand-in gh, one `sh`, has to answer."
  5000)

(def ^{:stratum 0} ^:private saved-gh-token "saved-tok-1111")

(deftest ^{:stratum 0} test-a-false-tokens-value-fails-the-profile
  (testing "given {:tokens false} → the profile fails as tokens that are not a map, and no fallback runs"
    (is (= {:valid? false :errors [(messages/t :profile/tokens-not-a-map)]}
           (profile/validate-profile {:tokens false})))
    (with-redefs [profile/env-value    (constantly nil)
                  profile/gh-cli-token (fn [& _] (throw (AssertionError. "no fallback runs past an invalid profile")))]
      (is (= :invalid-input (:anomaly/type (profile/resolve-token :github {:profile {:tokens false}})))))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private stand-in-gh
  "A gh that reads its token as gh does: a non-empty GH_TOKEN, else a
   non-empty GITHUB_TOKEN, else the token it saved."
  ["sh" "-c" (str "printf '%s\\n' \"${GH_TOKEN:-${GITHUB_TOKEN:-" saved-gh-token "}}\"")])

(deftest ^{:stratum 1} test-a-profile-path-that-is-not-a-regular-file-is-refused
  (testing "given a directory or a FIFO at the profile path → an :invalid-input
            anomaly naming the path, and no read of it"
    (fs/with-temp-dir [dir {}]
      (let [directory (str (fs/create-dir (fs/path dir profile-name)))
            fifo      (str (fs/path dir "profile-fifo.edn"))]
        (.waitFor (.start (ProcessBuilder. ^java.util.List ["mkfifo" fifo])))
        (with-redefs [profile-settings/settings (bound-to fifo-read-ms)]
          (doseq [path [directory fifo]]
            (let [r (profile/load-profile path)]
              (is (= :invalid-input (:anomaly/type r)) path)
              (is (= path (get-in r [:anomaly/data :profile/path])) path)
              (is (str/includes? (:anomaly/message r) path) path))))))))

(deftest ^{:stratum 1} test-a-profile-read-that-outlasts-its-bound-gives-a-timeout
  (testing "given a read that does not return → a :timeout anomaly naming the
            path and the bound, returned near the bound"
    (let [release (promise)]
      (with-redefs [profile/read-profile-file (blocked-read release)
                    profile-settings/settings (bound-to short-read-ms)]
        (try
          (let [path    (str "/stalled/" profile-name)
                started (System/nanoTime)
                r       (profile/load-profile path)
                elapsed (quot (- (System/nanoTime) started) 1000000)]
            (is (= :timeout (:anomaly/type r)))
            (is (= {:profile/path path :timeout-ms short-read-ms} (:anomaly/data r)))
            (is (str/includes? (:anomaly/message r) path))
            (is (< elapsed (* 20 short-read-ms)) (str elapsed " ms")))
          (finally (deliver release nil)))))))

(deftest ^{:stratum 1} test-an-interrupted-profile-read-gives-an-anomaly-and-keeps-the-flag
  (testing "given an interrupted caller → an :unavailable anomaly naming the
            path, and the thread's interrupt flag set again"
    (let [release (promise)]
      (with-redefs [profile/read-profile-file (blocked-read release)]
        (try
          (let [path (str "/interrupted/" profile-name)
                r    (do (.interrupt (Thread/currentThread))
                         (profile/load-profile path))
                flag (Thread/interrupted)]
            (is (true? flag))
            (is (= :unavailable (:anomaly/type r)))
            (is (= {:profile/path path} (:anomaly/data r))))
          (finally (deliver release nil)))))))

(deftest ^{:stratum 1} test-lookups-during-a-stalled-read-share-it
  (testing "given a read that ignores interruption and has not returned → a
            second lookup of the path waits on that read and starts no
            other, and both give the timeout"
    (let [reads   (atom 0)
          started (promise)
          release (promise)
          path    (str "/deaf/" profile-name)]
      (with-redefs [profile/read-profile-file (deaf-read reads started release)
                    profile-settings/settings (bound-to shared-read-ms)]
        (try
          (is (= [:timeout :timeout] (mapv #(:anomaly/type (profile/load-profile %)) [path path])))
          (is (deref started read-start-ms false) "the read started")
          (is (= 1 @reads))
          (finally (deliver release nil)))))))

(deftest ^{:stratum 1} test-a-lookup-after-a-read-ends-reads-again
  (testing "given two lookups of a profile, one after the other → two reads,
            so a lookup never gets an earlier lookup's profile"
    (let [reads (atom 0)
          path  (str "/readable/" profile-name)]
      (with-redefs [profile/read-profile-file (fn [_path] (swap! reads inc) {:tokens {:github "tok"}})]
        (is (= ["tok" "tok"] (mapv #(get-in (profile/load-profile %) [:tokens :github]) [path path])))
        (is (= 2 @reads))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-gh-starts-without-a-blank-token-variable
  (testing "given a blank GH_TOKEN and GITHUB_TOKEN → gh starts without them and gives its saved token"
    (with-redefs [profile/env-value (fn [name] (get {"GH_TOKEN" "  " "GITHUB_TOKEN" "\t"} name))]
      (is (= saved-gh-token (#'profile/gh-cli-token stand-in-gh gh-answer-ms)))))
  (testing "given a GH_TOKEN → gh starts with it"
    (with-redefs [profile/env-value (fn [name] (get {"GH_TOKEN" "env-tok-2222"} name))]
      (is (= "env-tok-2222" (#'profile/gh-cli-token stand-in-gh gh-answer-ms))))))
