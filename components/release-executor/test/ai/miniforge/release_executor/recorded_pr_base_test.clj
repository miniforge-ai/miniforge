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
(ns ai.miniforge.release-executor.recorded-pr-base-test
  "A PR an earlier attempt recorded as opened is reused only when its base,
   read back with `gh pr view`, is the release's base
   (`pipeline/step-create-pr`, `git/pr-base!`, `sandbox/pr-base!`)."
  (:require
   [ai.miniforge.release-executor.effects :as effects]
   [ai.miniforge.release-executor.fake-remote :as remote]
   [ai.miniforge.release-executor.git :as git]
   [ai.miniforge.release-executor.pipeline :as pipeline]
   [ai.miniforge.release-executor.pr-lookup :as pr-lookup]
   [ai.miniforge.release-executor.sandbox :as sandbox]
   [ai.miniforge.release-executor.sandbox.commands :as commands]
   [ai.miniforge.release-executor.shell :as shell]
   [ai.miniforge.release-executor.timeouts-config :as timeouts-config]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private recorded
  "The PR the creation record names."
  "https://github.com/me/r/pull/7")

(deftest ^{:stratum 0} test-the-fakes-base-filtered-lookup-misses-a-retargeted-pr
  (testing "given a PR the fake remote opened into feat/parent and GitHub then retargeted to main → a lookup into
            feat/parent lists none, one into every base lists it"
    (let [state (atom (assoc (remote/initial-state) :head "feat/x"))
          exec  (remote/executor state)
          find  (fn [base] (:pr (sandbox/find-pr! exec "fake-env" "feat/x" base "github.com/o/r" {})))]
      (sandbox/create-pr! exec "fake-env" {:title "t" :body "b" :base-branch "feat/parent"
                                           :repository "github.com/o/r"} {})
      (is (= "feat/parent" (:base (first (:prs @state)))) "precondition: opened into feat/parent")
      (swap! state assoc-in [:prs 0 :base] "main")
      (is (nil? (find "feat/parent")))
      (is (= 1 (:pr-number (find pr-lookup/any-base))))
      (is (= "main" (:pr-base (find pr-lookup/any-base)))))))

(defn- ^{:stratum 0} settled
  "`effects/transact!` for a creation an earlier attempt proposed at
   09:00:00Z and dispatched, leaving it mid-effect, at 12:00:00Z on this
   host's clock, settled as the effect store does: the reconciling
   lookup's match settles it, no match runs the creation again, and no
   answer leaves it pending, unresolved."
  [_dir _key _proposal effect-fn probe-fn]
  (let [probed (probe-fn {:effect/at         (java.time.Instant/parse "2026-12-29T09:00:00Z")
                          :effect/updated-at (java.time.Instant/parse "2026-12-29T12:00:00Z")})]
    (cond
      (nil? probed)              {:outcome :unresolved :detail :no-answer}
      (:effect/matched? probed)  {:outcome :done :observed (:effect/observed probed) :ran? false}
      :else                      (do (effect-fn) {:outcome :done :observed {} :ran? true}))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private view-args
  "The `gh pr view` arguments after the repository `-R` gives, if any."
  ["--json" "baseRefName" "--jq" ".baseRefName" "--" recorded])

(defn- ^{:stratum 1} resumed
  "The PR step of a release of feat/x into BASE (none when nil), on the
   host unless SANDBOX?, whose lookup lists no PR and whose creation record
   names `recorded`, with each gh call answering REPLY, {:exit :out :err}:
   [the state, each gh argv]."
  [base reply sandbox?]
  (let [calls (atom [])]
    (with-redefs [git/find-pr!      (fn [& _] {:success? true :pr nil})
                  sandbox/find-pr!  (fn [& _] {:success? true :pr nil})
                  effects/transact! (fn [& _] {:outcome :done :ran? false
                                               :observed {:pr/number 7 :pr/url recorded}})
                  shell/run-bounded (fn [argv _] (swap! calls conj argv) reply)
                  commands/exec!    (fn [_ _ argv & _]
                                      (swap! calls conj argv)
                                      (if (zero? (:exit reply))
                                        {:success? true :output (str/trim (:out reply))}
                                        {:success? false :output "" :error (:err reply)}))]
      [(pipeline/step-create-pr {:host-mode? (not sandbox?) :create-pr? true :worktree-path "/tmp/wt"
                                 :branch "feat/x" :base-branch base :release-meta {}
                                 :pr-repository "github.com/me/r"
                                 :provenance {:origin "run-1"}
                                 :context {:effect-store-dir "/tmp/effects"}})
       @calls])))

(deftest ^{:stratum 1} test-the-sandbox-base-read-is-bounded
  (testing "given no :timeout-ms, or one that is not positive → the read stops at the configured default; given a
            positive one → that"
    (let [seen (atom [])]
      (with-redefs [commands/exec! (fn [_ _ _ opts] (swap! seen conj (:timeout-ms opts))
                                     {:success? true :output "main"})]
        (doseq [opts [{} {:timeout-ms 0} {:timeout-ms -5} {:timeout-ms 1234}]]
          (sandbox/pr-base! nil "env" recorded "github.com/me/r" opts))
        (is (= [(get timeouts-config/timeouts :release-executor/default-timeout-ms)
                (get timeouts-config/timeouts :release-executor/default-timeout-ms)
                (get timeouts-config/timeouts :release-executor/default-timeout-ms)
                1234]
               @seen))))))

(defn- ^{:stratum 1} retargeted
  "The PR step of a release of feat/x into feat/parent at commit SHA, on
   the host unless SANDBOX?, whose earlier creation timed out mid-effect.
   GitHub lists one PR, #7, into main, merged, created at CREATED-AT (as
   GitHub's clock reads it), such as the creation's PR after GitHub
   retargeted it: `gh pr list` shows it only when no base is given, and
   `gh pr view` reads main. [the state, each gh argv]."
  [sha sandbox? created-at]
  (let [calls (atom [])
        merged (str "7\t" recorded "\tMERGED\t" sha "\tme\tr\tfalse\tmain\t" created-at "\n")
        reply  (fn [argv]
                 (case (nth argv 2)
                   "list"   (if (some #{"--base"} argv) "" merged)
                   "view"   "main\n"
                   "create" (str recorded "\n")
                   ""))
        git    {pr-lookup/branch-argv "feat/x" pr-lookup/push-url-argv "https://github.com/me/r.git"}]
    (with-redefs [effects/transact! settled
                  git/bounded-exec! (fn [_ argv _] {:success? true :output (get git argv "")})
                  shell/run-bounded (fn [argv _] (swap! calls conj argv) {:exit 0 :out (reply argv) :err ""})
                  commands/exec!    (fn [_ _ argv & _]
                                      (if-let [out (get git argv)]
                                        {:success? true :output out}
                                        (do (swap! calls conj argv) {:success? true :output (str/trim (reply argv))})))]
      [(pipeline/step-create-pr {:host-mode? (not sandbox?) :create-pr? true :worktree-path "/tmp/wt"
                                 :branch "feat/x" :base-branch "feat/parent" :commit-sha sha :release-meta {}
                                 :pr-repository "github.com/me/r"
                                 :provenance {:origin "run-1"}
                                 :context {:effect-store-dir "/tmp/effects"}})
       @calls])))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-recorded-pr-is-reused-only-into-the-release-s-base
  (doseq [sandbox? [false true]
          :let [side     (if sandbox? "sandbox" "host")
                expected (into ["gh" "pr" "view" "-R" "github.com/me/r"] view-args)
                main     {:exit 0 :out "main\n" :err ""}]]
    (testing (str side ": given the recorded PR's base read back as the release's base → it is reused, after one
                  gh pr view of that PR")
      (let [[state calls] (resumed "main" main sandbox?)]
        (is (= 7 (:pr-number state)))
        (is (:pr-reused? state))
        (is (= [expected] calls))))
    (testing (str side ": given a release into feat/parent whose recorded PR GitHub has since retargeted to main →
                  the release fails as :pr-unconfirmed naming both bases, and keeps no PR")
      (let [[state] (resumed "feat/parent" main sandbox?)
            message (get-in state [:failure :message])]
        (is (= :pr-unconfirmed (get-in state [:failure :type])))
        (is (str/includes? message "\"main\""))
        (is (str/includes? message "\"feat/parent\""))
        (is (nil? (:pr-number state)))))
    (testing (str side ": given gh failing to read the recorded PR's base → :pr-unconfirmed naming gh's error, and
                  no PR is kept")
      (let [[state] (resumed "main" {:exit 1 :out "" :err "HTTP 502"} sandbox?)]
        (is (= :pr-unconfirmed (get-in state [:failure :type])))
        (is (str/includes? (get-in state [:failure :message]) "HTTP 502"))
        (is (nil? (:pr-number state)))))
    (testing (str side ": given a release that names no base and a recorded PR into main → it is reused")
      (is (= 7 (:pr-number (first (resumed nil main sandbox?))))))))

(deftest ^{:stratum 2} test-a-pending-creation-github-retargeted-and-merged-is-not-opened-again
  (doseq [sandbox? [false true]
          :let [side (if sandbox? "sandbox" "host")
                sha  (apply str (repeat 40 "a"))]]
    (testing (str side ": given a creation left mid-effect whose PR GitHub retargeted to main and merged → the
                  reconciling lookup lists every base and finds it, the release fails as :pr-unconfirmed naming
                  both bases, and gh opens no PR")
      (doseq [created ["2026-12-29T12:00:05Z" "2026-12-29T11:58:00Z"]]
        (let [[state calls] (retargeted sha sandbox? created)
              message       (get-in state [:failure :message])]
          (is (= :pr-unconfirmed (get-in state [:failure :type])) created)
          (is (str/includes? message "\"main\"") created)
          (is (str/includes? message "\"feat/parent\"") created)
          (is (nil? (:pr-number state)) created)
          (is (not-any? #(= "create" (nth % 2)) calls) created)
          (is (= [true false] (map #(boolean (some #{"--base"} %)) (filter #(= "list" (nth % 2)) calls)))
              created))))
    (testing (str side ": given a creation left mid-effect and only an older PR from the branch into main, created
                  after the proposal but before the dispatch less the margin → it is not taken as the creation's: the
                  creation stays pending, the release fails as :pr-unresolved, and gh opens no PR")
      (let [[state calls] (retargeted sha sandbox? "2026-12-29T10:00:00Z")]
        (is (= :pr-unresolved (get-in state [:failure :type])))
        (is (nil? (:pr-number state)))
        (is (not-any? #(#{"create" "view"} (nth % 2)) calls))))))
