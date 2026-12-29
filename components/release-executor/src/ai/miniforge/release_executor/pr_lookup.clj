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
(ns ai.miniforge.release-executor.pr-lookup
  "Find the PR a release branch already has, so a retried or resumed
   release reuses it instead of opening a second one, and name the head a
   new PR is opened from. Shared by the host (git) and sandbox backends;
   each runs `lookup-argv` its own way."
  (:require [ai.miniforge.release-executor.messages :as msg]
            [ai.miniforge.release-executor.push-auth :as push-auth]
            [ai.miniforge.release-executor.result :as result]
            [clojure.string :as str])
  (:import [java.text ParsePosition]
           [java.time Instant]
           [java.time.format DateTimeFormatter]
           [java.time.temporal ChronoField]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private state-order
  "Which PR to prefer when a branch has several: an open one, then a
   merged one, then a closed one."
  {"OPEN" 0 "MERGED" 1 "CLOSED" 2})

(def ^{:private true :stratum 0} every-pr
  "A gh --limit that no listing reaches: gh reads one page after another
   until there are no more."
  (str Integer/MAX_VALUE))

(defn- ^{:stratum 0} from-push-repository?
  "True when a listed PR's head repository, its owner's `login`, its
   `repo-name` and `fork?` as gh prints them, is `repository`, the
   `<owner>/<name>` release pushes to, or the base repository when that is
   nil. gh lists a branch's PRs by the branch name alone, so any other
   repository's PR from a branch of that name is listed too, another of the
   same owner's included."
  [repository login repo-name fork?]
  (if repository
    (.equalsIgnoreCase ^String repository (str login "/" repo-name))
    (= "false" fork?)))

(def ^{:stratum 0} branch-argv
  "git command printing the checked-out branch. It prints nothing for a
   detached HEAD."
  ["git" "branch" "--show-current"])

(def ^{:stratum 0} push-url-argv
  "git command printing every URL a push to origin goes to, one per line:
   where release pushes its branch, so the PR's head is in the repository
   they name."
  ["git" "remote" "get-url" "--push" "--all" "origin"])

(defn ^{:stratum 0} pinned-argv
  "ARGV, a `gh pr <command> ...`, with `-R REPOSITORY` after the command,
   or ARGV as it is for nil REPOSITORY. REPOSITORY is
   `<host>/<owner>/<repo>`, as `push-auth/url-repository` reads origin.
   Every release gh PR command runs through it, on the host and in the
   sandbox."
  [argv repository]
  (if repository
    (let [[gh pr command & more] argv]
      (into [gh pr command "-R" repository] more))
    argv))

(defn ^{:stratum 0} create-argv
  "gh command opening a PR from `head` (gh's own detection when nil) into
   `base`, titled `title` with `body`."
  [title body base head]
  (cond-> ["gh" "pr" "create" "--title" title "--body" (or body "") "--base" base]
    head (into ["--head" head])))

(def ^{:stratum 0} default-base
  "The base a release's PR goes into when the release names none."
  "main")

(def ^{:stratum 0} any-base
  "The base `lookup-argv` takes to list a branch's PRs into every base."
  ::any-base)

(defn ^{:stratum 0} base-argv
  "gh command printing the base branch of the PR at `pr-url`, given after
   `--` so that no URL reads as an option."
  [pr-url]
  ["gh" "pr" "view" "--json" "baseRefName" "--jq" ".baseRefName" "--" pr-url])

(defn- ^{:stratum 0} url-repository
  "The `<owner>/<name>` that a git URL of that path names, without a `.git`
   suffix, or nil. Any host and port will do, and scp-style SSH needs no
   user, since ssh's own config can give one. A lone letter before the `:`
   is then a Windows drive, as git reads it. An owner can hold a `_`: a
   managed user's login does. nil for an address that holds a `%`
   (`push-auth/percent-encoded?`)."
  [url]
  (when-not (push-auth/percent-encoded? url)
    (some->> (or (re-matches #"(?i)(?:https?|ssh|git|git\+ssh|ssh\+git)://[^/]+/(.+)" (str url))
                 (re-matches #"(?:[^@/]+@[^@:/]+|[^@:/]{2,}):/?([^/].*)" (str url)))
             second
             (re-matches #"([A-Za-z0-9][A-Za-z0-9_-]*/[^/]+?)(?:\.git)?/?")
             second)))

(defn- ^{:stratum 0} sole-name
  "The one owner or repository `names` hold, as first written, or nil when
   they hold none, or several. GitHub ignores letter case in both."
  [names]
  (when (= 1 (count (distinct (map #(.toLowerCase ^String % java.util.Locale/ROOT) names))))
    (first names)))

(defn- ^{:stratum 0} stopped?
  "True for a shell-result whose command was interrupted or timed out."
  [r]
  (boolean (or (:interrupted? r) (:timed-out? r))))

(defn- ^{:stratum 0} lookup-output
  "Trimmed output of a succeeded lookup, or nil."
  [r]
  (when (result/succeeded? r)
    (not-empty (str/trim (get r :output "")))))

(defn- ^{:stratum 0} parsed-instant
  "The Instant `text`, an ISO-8601 UTC time as gh prints createdAt, names,
   or nil when all of `text` does not read as one. It parses without
   throwing (`DateTimeFormatter/parseUnresolved`), so no catch is needed."
  [^String text]
  (let [pos    (ParsePosition. 0)
        parsed (.parseUnresolved DateTimeFormatter/ISO_INSTANT text pos)]
    ;; nil for text that does not parse, such as a date with no such
    ;; month; a parse that stops early leaves text after the time.
    (when (and parsed (= (.getIndex pos) (count text)))
      (Instant/ofEpochSecond (.getLong parsed ChronoField/INSTANT_SECONDS)
                             (.getLong parsed ChronoField/NANO_OF_SECOND)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} this-creation?
  "True when `pr`, from `parse-lookup`, can be the PR a creation into
   `intended` that was recorded at `recorded-at` (an Instant, this host's
   clock) opened: it is into `intended`, or GitHub's createdAt is at or
   after `recorded-at` less `margin-ms`. Two clocks are compared, so the
   margin covers their skew. A PR into another base with no createdAt, or
   one that does not read as an ISO-8601 UTC time, is not."
  [pr intended ^Instant recorded-at margin-ms]
  (boolean
   (or (= intended (:pr-base pr))
       (when-let [created (some-> (:pr-created-at pr) parsed-instant)]
         (and recorded-at (not (.isBefore ^Instant created (.minusMillis recorded-at (long margin-ms)))))))))

(defn ^{:stratum 1} lookup-argv
  "gh command listing every PR, in any state, into `base` (main when nil,
   as the PR's creation takes it; every base for `any-base`) whose head is
   a branch named `branch`, in any fork: one tab-separated `number url
   state head-sha head-owner head-name fork? base created-at` line per PR,
   newest first,
   nothing when there is none. A PR from the branch into another base is
   not this release's: a stacked release into a parent branch opens its
   own. No limit: other forks' PRs must not push the branch's own off the
   list."
  [branch base]
  (into ["gh" "pr" "list" "--head" branch]
        (concat (when-not (= any-base base) ["--base" (or base default-base)])
                ["--state" "all" "--limit" every-pr
                 "--json" (str "number,url,state,headRefOid,headRepositoryOwner,headRepository,isCrossRepository,"
                               "baseRefName,createdAt")
                 "--jq" (str ".[] | [.number, .url, .state, .headRefOid, .headRepositoryOwner.login,"
                             " .headRepository.name, .isCrossRepository, .baseRefName, .createdAt] | @tsv")])))

(defn ^{:stratum 1} open-url
  "The URL in `open-argv` output of the PR whose head is in `repository`
   (`from-push-repository?`). nil when the output has none."
  [repository output]
  (some (fn [line]
          (let [[url login repo-name fork?] (str/split line #"\t")]
            (when (from-push-repository? repository login repo-name fork?) url)))
        (str/split-lines (str output))))

(defn ^{:stratum 1} open-argv
  "gh command listing the open PRs into `base` whose head is a branch
   named `branch`, in any fork: one tab-separated `url head-owner head-name
   fork?` line per PR, nothing when there is none."
  [branch base]
  ["gh" "pr" "list" "--head" branch "--base" base "--limit" every-pr
   "--json" "url,headRepositoryOwner,headRepository,isCrossRepository"
   "--jq" ".[] | [.url, .headRepositoryOwner.login, .headRepository.name, .isCrossRepository] | @tsv"])

(defn ^{:stratum 1} head-ref
  "The `gh pr create --head` value for `branch` pushed to `push-urls`, the
   output of `push-url-argv`: `<owner>:<branch>` when the URLs name exactly
   one owner, else `branch` alone. gh reads a bare branch as a branch in
   the base repository; the owner keeps a fork's PR pointing at the fork
   when gh resolves the base to another remote. Push URLs that name
   different owners (a mirror beside the repository) do not say which one
   holds the PR head, so no owner is given."
  [push-urls branch]
  (if-let [owner (->> (str/split-lines (str push-urls))
                      (keep url-repository)
                      (map #(first (str/split % #"/")))
                      sole-name)]
    (str owner ":" branch)
    branch))

(defn- ^{:stratum 1} push-repository
  "The `<owner>/<name>` that `push-urls`, the output of `push-url-argv`,
   name, or nil when they name none, or several: those do not say which one
   holds the PR head."
  [push-urls]
  (sole-name (keep url-repository (str/split-lines (str push-urls)))))

(defn ^{:stratum 1} parse-lookup
  "The PR whose head is in `repository`, from `lookup-argv` output, as
   {:pr-number :pr-url :pr-state :pr-head-sha :pr-base :pr-created-at},
   the last two nil when the line has none: an open PR before a merged
   one before a closed one, the newest within a state. A PR from another
   repository's branch of the same name is not it
   (`from-push-repository?`). nil when the output lists none."
  [repository output]
  (->> (str/split-lines (str output))
       (keep (fn [line]
               (let [[number url state head-sha login repo-name fork? base created-at]
                     (str/split (str/trim line) #"\t")
                     n (some-> number parse-long)]
                 (when (and n (not (str/blank? url)) (contains? state-order state)
                            (from-push-repository? repository login repo-name fork?))
                   {:pr-number n :pr-url url :pr-state state :pr-head-sha head-sha
                    :pr-base (not-empty base) :pr-created-at (not-empty created-at)}))))
       ;; sort-by is stable, so gh's newest-first order holds within a state.
       (sort-by (comp state-order :pr-state))
       first))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} head-from-lookups
  "The PR head from create-pr!'s two git lookups, the shell-results of
   `branch-argv` and `push-url-argv`. {:stopped r} when either was
   interrupted or timed out, or, with r a failure saying so, when a push
   URL holds a `%` (`push-auth/percent-encoded?`): gh must not start.
   Else {:branch b :head h :repository r}: the first two nil when no
   branch was read, the last nil when the URLs do not name one
   repository."
  [branch-r url-r]
  (let [stopped   (first (filter stopped? [branch-r url-r]))
        push-urls (lookup-output url-r)]
    (cond
      stopped {:stopped stopped}

      (some push-auth/percent-encoded? (str/split-lines (str push-urls)))
      {:stopped (result/shell-failure (msg/t :pr/push-url-encoded))}

      :else
      (let [branch (lookup-output branch-r)]
        {:branch     branch
         :head       (some->> branch (head-ref push-urls))
         :repository (push-repository push-urls)}))))
