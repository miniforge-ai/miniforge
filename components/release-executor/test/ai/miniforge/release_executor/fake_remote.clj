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
(ns ai.miniforge.release-executor.fake-remote
  "A stateful stand-in for a sandbox worktree, its origin and GitHub: a
   dag/TaskExecutor that answers the release executor's git and gh
   commands from one state atom (local branches, HEAD, pushed branches,
   PRs), so a test can release, release again, and count what reached the
   remote."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [babashka.fs :as fs]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} initial-state
  "One dirty worktree on main, an origin with main only, no PRs, and an
   empty effect store of its own (the release's durable effect records
   belong to the same world, and must never reach the real miniforge
   home)."
  []
  {:branches #{"main"} :head "main" :dirty? true :commits 0
   :pushed {} :prs []
   :effect-store-dir (str (fs/create-temp-dir {:prefix "release-effects-"}))})

(defn- ^{:stratum 0} command-line
  "COMMAND as one line, without the `-R <repository>` a gh PR command
   carries (`pr-lookup/pinned-argv`)."
  [command]
  (str/replace (if (string? command) command (str/join " " command)) #"^(gh pr \S+) -R \S+" "$1"))

(defn- ^{:stratum 0} ok
  ([] (ok ""))
  ([stdout] {:exit-code 0 :stdout stdout :stderr ""}))

(defn- ^{:stratum 0} fail [stderr]
  {:exit-code 1 :stdout "" :stderr stderr})

(defn- ^{:stratum 0} unauthenticated?
  "True when `state` stands for an origin that answers ls-remote only with
   git credentials and `line` is a git ls-remote that did not ask for them."
  [state line opts]
  (and (:ls-remote-needs-credentials? state)
       (str/starts-with? line "git ls-remote")
       (not (:git-credentials? opts))))

(defn- ^{:stratum 0} last-word [line]
  (last (str/split line #"\s+")))

(defn- ^{:stratum 0} pr-lines
  "gh's lines for the PRs whose head branch is named `branch` and, when
   `base` is given, whose base is `base`, newest first, each ending in its
   base and createdAt. A PR with a :fork-owner is from that owner's fork,
   the others from the base repository, o/r; like gh, it lists both."
  [prs branch base]
  (->> prs
       (filter #(and (= branch (:head %)) (or (nil? base) (= base (:base %)))))
       reverse
       (map #(str (:number %) "\t" (:url %) "\t" (:state %) "\t" (:head-sha %)
                  "\t" (:fork-owner % "o") "\tr\t" (some? (:fork-owner %))
                  "\t" (:base %) "\t" (:created-at % "")))
       (str/join "\n")))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} answer!
  "Apply one command to `state` (an atom) and return the executor's reply."
  [state command]
  (let [line (command-line command)
        {:keys [branches head dirty? commits prs]} (swap! state update :log (fnil conj []) line)
        sha (str "sha-" commits)]
    (cond
      (str/starts-with? line "git symbolic-ref") (ok "refs/remotes/origin/main")
      (str/starts-with? line "git branch --show-current") (ok (str head))
      (str/starts-with? line "git checkout -b ")
      (let [b (last-word line)]
        (if (contains? branches b)
          (fail (str "fatal: a branch named '" b "' already exists"))
          (do (swap! state #(-> % (update :branches conj b) (assoc :head b))) (ok))))
      (str/starts-with? line "git rev-parse --verify")
      (if (contains? branches (str/replace (last-word line) "refs/heads/" "")) (ok) (fail ""))
      (str/starts-with? line "git merge-base --is-ancestor") (ok)
      (str/starts-with? line "git checkout ")
      (do (swap! state assoc :head (last-word line)) (ok))
      (str/starts-with? line "git diff --cached --name-only") (ok (if dirty? "src/a.clj" ""))
      (str/starts-with? line "git rev-list --count")
      (ok (if (:merged-into-base? @state) "0" (str commits)))
      (str/includes? line "--numstat") (ok "1\t0\tsrc/a.clj")
      (str/includes? line "-U0") (ok "+(ns a)")
      (str/starts-with? line "git commit -m")
      (do (swap! state #(-> % (assoc :dirty? false) (update :commits inc))) (ok))
      (str/starts-with? line "git rev-parse HEAD") (ok sha)
      (str/starts-with? line "git push -u --recurse-submodules=no origin ")
      (do (swap! state assoc-in [:pushed (last (str/split (last-word line) #":refs/heads/"))] sha) (ok))
      (str/starts-with? line "git config --get-regexp")
      (ok (get @state :origin-keys (str "remote.origin.url " (get @state :origin-url "git@github.com:o/r.git"))))
      (str/starts-with? line "git remote get-url --push")
      (ok (get @state :push-url (get @state :origin-url "git@github.com:o/r.git")))
      (str/starts-with? line "git remote get-url")
      (ok (get @state :origin-url "git@github.com:o/r.git"))
      (str/starts-with? line "git ls-remote origin refs/heads/")
      (let [b (str/replace (last-word line) "refs/heads/" "")]
        (ok (if-let [pushed (get-in @state [:pushed b])] (str pushed "\trefs/heads/" b) "")))
      (and (:gh-down? @state) (str/starts-with? line "gh pr list"))
      (fail "error connecting to api.github.com")
      (str/starts-with? line "gh pr list --head ")
      (ok (pr-lines prs (nth (str/split line #"\s+") 4) (second (re-find #"--base (\S+)" line))))
      (str/starts-with? line "gh pr create")
      (let [n (inc (count prs))
            url (str "https://github.com/o/r/pull/" n)]
        (swap! state update :prs conj {:number n :url url :state "OPEN" :head head
                                       :head-sha (get-in @state [:pushed head])
                                       :base (second (re-find #"--base (\S+)" line))
                                       :created-at (str (java.time.Instant/now))})
        (ok url))
      (str/starts-with? line "gh pr view --json baseRefName ")
      (ok (str (some #(when (= (last-word line) (:url %)) (:base %)) prs)))
      :else (ok))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} executor
  "A TaskExecutor over `state` (an atom from initial-state). `before` and
   `after`, fns of [state command-line] called before a command runs and
   after it took effect, can throw to stand for a crash at that point. A
   map `before` returns is the command's reply instead (a command that
   fails without taking effect). With :ls-remote-needs-credentials? in the
   state, a git ls-remote whose opts lack :git-credentials? fails, as
   against a private HTTPS origin."
  ([state] (executor state (fn [_ _]) (fn [_ _])))
  ([state before] (executor state before (fn [_ _])))
  ([state before after]
   (reify
     dag/TaskExecutor
     (executor-type [_] :fake-remote)
     (available? [_] (dag/ok {:available? true}))
     (acquire-environment! [_ _ _] (dag/ok {:environment-id "fake-env"}))
     (execute! [_ _env-id command opts]
       (let [line  (command-line command)
             reply (before state line)]
         (cond
           (map? reply) (dag/ok reply)
           (unauthenticated? @state line opts)
           (dag/ok (fail "fatal: could not read Username for 'https://github.com'"))
           :else
           (let [reply (answer! state command)]
             (after state line)
             (dag/ok reply)))))
     (copy-to! [_ _ _ _] (dag/ok {}))
     (copy-from! [_ _ _ _] (dag/ok {}))
     (release-environment! [_ _] (dag/ok {:released? true}))
     (environment-status [_ _] (dag/ok {:status :running})))))
