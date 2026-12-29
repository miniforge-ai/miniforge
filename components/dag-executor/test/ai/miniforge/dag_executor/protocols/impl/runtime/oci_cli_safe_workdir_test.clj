;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under Apache 2.0.
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli-safe-workdir-test
  "A capsule given a repo URL marks its workdir, and nothing wider, safe for
   git, in an entry numbered after the git config the caller or the image
   already sets."
  (:require
   [ai.miniforge.dag-executor.protocols.executor :as proto]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli :as oci-cli]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli-test-support :refer [after-clean-listing recorded-remote-executor]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.container :as oci-ctr]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.git-credentials :as oci-git]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.launch :as launch]
   [ai.miniforge.dag-executor.result :as result]
   [ai.miniforge.dag-executor.workspace :as workspace]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private digest (str "sha256:" (apply str (repeat 64 \a))))

(defn- ^{:stratum 0} entry [i dir]
  {(str "GIT_CONFIG_KEY_" i) "safe.directory" (str "GIT_CONFIG_VALUE_" i) dir})

(defn- ^{:stratum 0} git-config [env]
  (into {} (filter #(str/starts-with? (key %) "GIT_CONFIG")) env))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-workdir-entry-follows-the-git-config-already-set
  (testing "given no git config → entry 0, the rest of the env kept"
    (is (= (merge {"A" "1" "GIT_CONFIG_COUNT" "1"} (entry 0 "/workspace"))
           (workspace/safe-workdir-env {"A" "1"} {} "/workspace"))))
  (testing "given two entries of the caller's → entry 2, theirs kept"
    (let [caller {"GIT_CONFIG_COUNT" "2" "GIT_CONFIG_KEY_0" "a.b" "GIT_CONFIG_VALUE_0" "1"
                  "GIT_CONFIG_KEY_1" "c.d" "GIT_CONFIG_VALUE_1" "2"}]
      (is (= (merge caller {"GIT_CONFIG_COUNT" "3"} (entry 2 "/w"))
             (workspace/safe-workdir-env caller {"GIT_CONFIG_COUNT" "5"} "/w")))))
  (testing "given only the image's entry → entry 1, the image's left to its ENV"
    (is (= (merge {"GIT_CONFIG_COUNT" "2"} (entry 1 "/w"))
           (workspace/safe-workdir-env {} {"GIT_CONFIG_COUNT" "1" "GIT_CONFIG_KEY_0" "http.proxy"
                                           "GIT_CONFIG_VALUE_0" "http://p:3128"} "/w"))))
  (testing "given the image's count blanked, as for an untrusted capsule → entry 0"
    (is (= (merge {"GIT_CONFIG_COUNT" "1"} (entry 0 "/w"))
           (workspace/safe-workdir-env {"GIT_CONFIG_COUNT" ""} {"GIT_CONFIG_COUNT" "3"} "/w")))))

(deftest ^{:stratum 1} test-only-a-capsule-given-a-repo-gets-the-entry
  (testing "given a repo URL → the plan marks its workdir, at either trust level"
    (doseq [trust [:trusted :untrusted]]
      (is (= (merge {"GIT_CONFIG_COUNT" "1"} (entry 0 "/src"))
             (git-config (:env (launch/build-launch-plan digest {:repo-url "https://h/r.git" :workdir "/src"
                                                                 :trust-level trust :agent-backend :claude}
                                                         {}))))
          (str trust))))
  (testing "given no workdir → the default one"
    (is (= "/workspace" (get-in (launch/build-launch-plan digest {:repo-url "https://h/r.git" :agent-backend :claude} {})
                                [:env "GIT_CONFIG_VALUE_0"]))))
  (testing "given an untrusted capsule's dropped git config → the entry kept"
    (is (= (merge {"GIT_CONFIG_COUNT" "1"} (entry 0 "/workspace"))
           (git-config (:env (launch/build-launch-plan digest {:repo-url "https://h/r.git" :agent-backend :claude
                                                               :env {"GIT_CONFIG_COUNT" "1" "GIT_CONFIG_KEY_0" "a.b"
                                                                     "GIT_CONFIG_VALUE_0" "Authorization: x"}}
                                                       {}))))))
  (testing "given an image with one git config entry → the entry after it, or entry 0 once untrusted blanks it"
    (let [image-env {"GIT_CONFIG_COUNT" "1" "GIT_CONFIG_KEY_0" "http.proxy" "GIT_CONFIG_VALUE_0" "http://p:3128"}
          plan-git  #(git-config (:env (launch/build-launch-plan digest {:repo-url "https://h/r.git" :trust-level %
                                                                         :agent-backend :claude}
                                                                 image-env)))]
      (is (= (merge {"GIT_CONFIG_COUNT" "2"} (entry 1 "/workspace")) (plan-git :trusted)))
      (is (= (merge {"GIT_CONFIG_COUNT" "1"} (entry 0 "/workspace")) (plan-git :untrusted)))))
  (testing "given no repo URL → no git config"
    (is (= {} (git-config (:env (launch/build-launch-plan digest {:workdir "/src" :trust-level :trusted
                                                                  :agent-backend :claude} {})))))))

(deftest ^{:stratum 1} test-a-commands-own-git-config-follows-the-containers
  (let [push-retry {"GIT_CONFIG_COUNT" "2" "GIT_CONFIG_KEY_0" "url.https://github.com/.insteadOf"
                    "GIT_CONFIG_VALUE_0" "git@github.com:" "GIT_CONFIG_KEY_1" "http.https://github.com/.extraHeader"
                    "GIT_CONFIG_VALUE_1" ""}
        retry-at-1 {"GIT_CONFIG_KEY_1" "url.https://github.com/.insteadOf" "GIT_CONFIG_VALUE_1" "git@github.com:"
                    "GIT_CONFIG_KEY_2" "http.https://github.com/.extraHeader" "GIT_CONFIG_VALUE_2" ""}
        first-lock "core.hooksPath"
        run!       (fn [executor opts]
                     (let [seen (atom nil) inspects (atom [])]
                       (with-redefs [oci-git/resolve-git-token (fn [_url _opts] nil)
                                     oci-ctr/container-git-count (fn [_ id _] (swap! inspects conj id) 1)
                                     oci-ctr/exec-in-container (after-clean-listing
                                                                (fn [_d _id _cmd o _started] (reset! seen o)
                                                                  (result/ok {:exit-code 0})))]
                         (proto/execute! executor "c1" ["git" "push"] opts))
                       [(git-config (:env @seen)) @inspects]))
        plain      (oci-cli/create-docker-executor {:image "test:latest"})]
    (testing "given no credential and no :git-credentials? → numbered after the container's one entry"
      (doseq [executor [plain (recorded-remote-executor)]]
        (is (= [(merge {"GIT_CONFIG_COUNT" "3"} retry-at-1) ["c1"]] (run! executor {:env push-retry})))))
    (testing "given :git-credentials? and no credential → the same entries, then the locks"
      (let [[config inspects] (run! (recorded-remote-executor) {:git-credentials? true :env push-retry})]
        (is (= retry-at-1 (select-keys config (keys retry-at-1))))
        (is (= first-lock (get config "GIT_CONFIG_KEY_3")))
        (is (= ["c1"] inspects))))
    (testing "given a count of its own and no entries → the container's count, so its entries stay"
      (is (= [{"GIT_CONFIG_COUNT" "1"} ["c1"]] (run! plain {:env {"GIT_CONFIG_COUNT" ""}})))
      (is (= first-lock (get-in (run! (recorded-remote-executor) {:git-credentials? true :env {"GIT_CONFIG_COUNT" "0"}})
                                [0 "GIT_CONFIG_KEY_1"]))))
    (testing "given a command with no git config of its own → no inspect without :git-credentials?;
              with it, the locks after the container's entry"
      (is (= [{} []] (run! plain {:env {"A" "1"}})))
      (let [[config inspects] (run! (recorded-remote-executor) {:git-credentials? true :env {"A" "1"}})]
        (is (= first-lock (get config "GIT_CONFIG_KEY_1")))
        (is (= ["c1"] inspects))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli-safe-workdir-test)
  :leave-this-here)
