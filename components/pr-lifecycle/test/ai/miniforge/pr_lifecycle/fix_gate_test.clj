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
(ns ai.miniforge.pr-lifecycle.fix-gate-test
  "The gate's address, options and environment, with the helper check,
   the gpg home check, the signer pins and the ssh lookup stubbed:
   nothing runs."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.fix-gate :as sut]
   [ai.miniforge.pr-lifecycle.fix-git-pins :as pins]
   [ai.miniforge.pr-lifecycle.fix-gpg-home :as gpg-home]
   [ai.miniforge.pr-lifecycle.fix-helper-paths :as helper-paths]
   [ai.miniforge.pr-lifecycle.fix-signer :as signer]
   [ai.miniforge.pr-lifecycle.fix-helpers :as helpers]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} host-env
  "The environment the gate is given: what the clean environment keeps,
   and variables it drops."
  {"PATH" "/usr/bin" "HOME" "/h" "GIT_ASKPASS" "/a" "GIT_DIR" "/other" "GIT_TRACE_CURL" "1"
   "GIT_SSL_NO_VERIFY" "1" "GIT_EXEC_PATH" "/e" "GIT_SSH" "/s"})

(defn ^{:stratum 0} entry
  "A local-config listing entry `k` = `v`."
  [k v]
  {:scope "local" :origin "file:.git/config" :key k :value v})

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} kept
  "What the clean environment keeps of `host-env`."
  (select-keys host-env ["PATH" "HOME" "GIT_ASKPASS"]))

(defn ^{:stratum 1} gate
  "`sut/gate` on `host-env` for `url` and `direction`, the helper check
   answering ok with `listing` (or `check`'s answer) and recording the
   environment it was given in `seen`, the gpg home check answering
   `gpg` (else ok with the home /gh) and recording its environment as :gpg in `seen`'s
   metadata, the signer pins answering `signer` (else ok with one
   option), and ssh found at `ssh`."
  [seen listing url direction & {:keys [ssh check gpg signer]}]
  (with-redefs [helpers/check (fn [_ env _direction]
                                (reset! seen env)
                                (or check (dag/ok {:listing listing :context {} :exec-path "/x"})))
                gpg-home/check (fn [_ctx _worktree env]
                                 (swap! seen vary-meta assoc :gpg env)
                                 (or gpg (dag/ok "/gh")))
                signer/pins (fn [_listing _ctx] (or signer (dag/ok ["-c" "gpg.format=openpgp"])))
                helper-paths/program-path (constantly (when ssh {:program/path ssh}))]
    (sut/gate "/w" host-env url direction)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-gate-gives-the-checked-address-the-pins-and-the-clean-environment
  (let [seen (atom nil)
        rewrite [(entry "url.https://github.com/o/r.insteadof" "https://github.com/o/r.git")]]
    (testing "given an insteadOf that rewrites the URL to another form of the same repository → that rewrite as :url, the pinned options, the clean environment with the https pins, and the check run on the clean environment"
      (let [{:keys [url args env]} (:data (gate seen rewrite "https://github.com/o/r.git" :fetch))]
        (is (= "https://github.com/o/r" url))
        (is (= pins/pinned-args args))
        (is (= (merge kept (pins/pinned-env "https" nil)) env))
        (is (= kept @seen))))
    (testing "given :local → no address, no transport allowed, GNUPGHOME the gpg home check's home, the signer's pins after the pinned options, and no address check, so an http setting it refuses passes"
      (let [{:keys [url args env]} (:data (gate seen [(entry "http.proxy" "http://p")] nil :local))]
        (is (= [nil "" "/gh"] [url (get env "GIT_ALLOW_PROTOCOL") (get env "GNUPGHOME")]))
        (is (= (conj pins/pinned-args "-c" "gpg.format=openpgp") args))))
    (testing "given :local and a signer refusal → that refusal; given :fetch → no signer pins"
      (let [refused (dag/err :git-signer-refused "refused" {:problem :fix/signer-unsafe})]
        (is (= refused (gate seen [] nil :local :signer refused)))
        (is (= pins/pinned-args (get-in (gate seen [] "https://github.com/o/r" :fetch :signer refused) [:data :args])))))
    (testing "given a helper refusal → that refusal; given a rewrite to another host → refused"
      (let [refused (dag/err :fix-helper-refused "refused" {})]
        (is (= refused (gate seen [] "https://github.com/o/r" :push :check refused))))
      (is (= :git-target-refused
             (get-in (gate seen [(entry "url.https://evil.example/o/r.insteadof" "https://github.com/o/r")]
                           "https://github.com/o/r" :fetch)
                     [:error :code]))))
    (testing "given :local → the gpg home check on the clean environment, and its refusal returned; given :fetch or :push → no gpg home check"
      (let [refused (dag/err :fix-gpg-home-refused "refused" {:path ".gh"})]
        (is (= refused (gate seen [] nil :local :gpg refused)))
        (is (= kept (:gpg (meta @seen))))
        (doseq [direction [:fetch :push]]
          (is (dag/ok? (gate seen [] "https://github.com/o/r" direction :gpg refused)) (name direction))
          (is (nil? (:gpg (meta @seen))) (name direction)))))
    (testing "given an ssh address and the ssh program found → GIT_SSH_COMMAND runs it; given none found → refused"
      (is (= (pins/pinned-env "ssh" "/usr/bin/ssh")
             (select-keys (get-in (gate seen [] "git@github.com:o/r" :push :ssh "/usr/bin/ssh") [:data :env])
                          (keys (pins/pinned-env "ssh" "/usr/bin/ssh")))))
      (is (= :fix/target-no-ssh (get-in (gate seen [] "git@github.com:o/r" :push) [:error :data :problem]))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
