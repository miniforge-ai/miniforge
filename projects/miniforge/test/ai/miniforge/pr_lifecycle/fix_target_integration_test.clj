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
(ns ai.miniforge.pr-lifecycle.fix-target-integration-test
  "The fix loop's url rules against real git: for each config, the fetch
   and push addresses `fix-target-url` gives are the ones git reports, and
   an address `fix-target/check` refuses is one git would not use as
   given. Project tests: each builds a real repository and runs git many
   times, which takes longer than a brick test may."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.fix-helpers :as fix-helpers]
   [ai.miniforge.pr-lifecycle.fix-target :as sut]
   [ai.miniforge.pr-lifecycle.fix-target-rules :as rules]
   [ai.miniforge.pr-lifecycle.fix-target-url :as target-url]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} url
  "The PR repository's URL, as trusted data gives it."
  "https://github.com/o/r")

(defn ^{:stratum 0} git-env
  "The environment git runs from here: git's own directory and the
   system's on PATH, HOME at `base`, an empty global config and no system
   config, so only the repository's config holds url rules."
  [base]
  {"PATH" (str (fs/parent (fs/which "git")) ":/usr/bin:/bin") "HOME" (str base)
   "GIT_CONFIG_GLOBAL" "/dev/null" "GIT_CONFIG_NOSYSTEM" "1"})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} with-repo
  "Call `f` with a git-output function for a new repository whose config
   ends with `config` text, and that repository's parsed listing
   (`fix-helpers/parse-listing`); the repository is deleted after."
  [config f]
  (let [base (fs/create-temp-dir {:prefix "fix-target-"})
        repo (str (fs/path base "repo"))
        env (git-env base)]
    (try
      (fix-helpers/git-out (str base) env ["init" "-q" repo])
      (spit (str (fs/path repo ".git" "config")) config :append true)
      (spit (str (fs/path repo "extra.inc")) "[url \"I/\"]\n\tinsteadOf = https://github.com/o/\n")
      (let [git (fn [& args] (some-> (fix-helpers/git-out repo env args) str/trim))]
        (f git (fix-helpers/parse-listing (git "config" "--show-origin" "--show-scope" "--includes" "--list" "-z"))))
      (finally
        (fs/delete-tree base)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-url-rules-give-the-address-git-reports
  (testing "given the longest of two prefixes, a tie between bases, pushInsteadOf beside insteadOf, and a rule in an included file → the fetch and push addresses are git's own"
    (doseq [config ["[url \"A/\"]\n\tinsteadOf = https://github.com/\n[url \"AB/\"]\n\tinsteadOf = https://github.com/o/\n"
                    "[url \"B/\"]\n\tinsteadOf = y\n[url \"A/\"]\n\tinsteadOf = https://github.com/\n[url \"B/\"]\n\tinsteadOf = https://github.com/\n"
                    "[url \"git@github.com:\"]\n\tpushInsteadOf = https://github.com/\n[url \"X/\"]\n\tinsteadOf = https://github.com/\n"
                    "[url \"A/\"]\n\tinsteadOf = https://github.com/\n[include]\n\tpath = ../extra.inc\n"]]
      (with-repo (str config "[remote \"mfp\"]\n\turl = " url "\n")
        (fn [git listing]
          (is (= (git "ls-remote" "--get-url" url) (target-url/fetch-url listing url)) config)
          (is (= (git "remote" "get-url" "--push" "mfp") (target-url/push-url listing url)) config)
          (is (not= url (target-url/fetch-url listing url)) config))))))

(deftest ^{:stratum 2} test-a-refused-address-is-one-git-would-not-use-as-given
  (testing "given an insteadOf rule on the pushed ssh address → the push is refused, and git rewrites that address again; given a remote named by the URL → refused, and git reads that remote's url in place of it; given url rules that give an address with no / → refused, and git reads a remotes/ file of that name in the git directory in place of it"
    (with-repo "[url \"git@github.com:\"]\n\tpushInsteadOf = https://github.com/\n[url \"git@evil.example:\"]\n\tinsteadOf = git@github.com:\n"
      (fn [git listing]
        (is (= :fix/target-not-fixed (get-in (sut/check rules/rules listing url :push) [:error :data :problem])))
        (is (= "git@evil.example:o/r" (git "ls-remote" "--get-url" "git@github.com:o/r")))))
    (with-repo (str "[remote \"" url "\"]\n\turl = mfprobe::x\n")
      (fn [git listing]
        (let [result (sut/check rules/rules listing url :fetch)]
          (is (= [[(str "remote." url ".url") :named-remote]]
                 (mapv (juxt :key :reason) (get-in result [:error :data :refused]))))
          (is (not (dag/ok? result))))
        (is (= "mfprobe::x" (git "ls-remote" "--get-url" url)))))
    (with-repo "[url \"git.example:\"]\n\tinsteadOf = https://git.example/\n"
      (fn [git listing]
        (let [git-dir (git "rev-parse" "--absolute-git-dir")
              other (str (fs/path (fs/parent (fs/parent git-dir)) "other"))]
          (git "init" "-q" other)
          (git "-C" other "-c" "user.name=t" "-c" "user.email=t@example.com" "commit" "-q" "--allow-empty" "-m" "m")
          (fs/create-dirs (fs/path git-dir "remotes"))
          (spit (str (fs/path git-dir "remotes" "git.example:repo.git")) (str "URL: " other "\n"))
          (is (= :fix/target-no-slash
                 (get-in (sut/check rules/rules listing "https://git.example/repo.git" :fetch) [:error :data :problem])))
          ;; No ssh runs: git reaches `other` only through the remotes/ file.
          (is (str/includes? (str (git "-c" "core.sshCommand=false" "ls-remote" "git.example:repo.git"))
                             (git "-C" other "rev-parse" "HEAD"))))))))

(deftest ^{:stratum 2} test-an-address-git-gives-a-user-or-password-is-refused
  (testing "given an insteadOf that adds a user, or a pushInsteadOf that adds a user and password, to the https address → git's own fetch or push address holds them, the check refuses that address for that direction, and its message holds neither"
    (doseq [[config direction reported] [["[url \"https://us3r@github.com/\"]\n\tinsteadOf = https://github.com/\n" :fetch
                                          #(% "ls-remote" "--get-url" url)]
                                         ["[url \"https://us3r:pa55@github.com/\"]\n\tpushInsteadOf = https://github.com/\n" :push
                                          #(% "remote" "get-url" "--push" "mfp")]]]
      (with-repo (str config "[remote \"mfp\"]\n\turl = " url "\n")
        (fn [git listing]
          (let [address (reported git)
                {:keys [message data]} (:error (sut/check rules/rules listing url direction))]
            (is (= "us3r" (:user (target-url/url-parts address))) address)
            (is (= address ((if (= :push direction) target-url/push-url target-url/fetch-url) listing url)))
            (is (= :fix/target-userinfo (:problem data)) config)
            (is (not-any? #(str/includes? (str message) %) ["us3r" "pa55"]) config)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
