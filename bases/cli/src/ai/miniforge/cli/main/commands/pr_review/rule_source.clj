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
(ns ai.miniforge.cli.main.commands.pr-review.rule-source
  "Whether the PR under review changes the rules it is reviewed against.
   The review reads its standards directory or pack file from the working
   directory. By path that can be the PR's own checkout, and the URL flow,
   which reviews the PR in a worktree, may run from a checkout on the PR's
   branch, so the PR could remove or loosen the rules it is checked by.

   Each git command runs with `release/local-git-env`: a git hook exports
   GIT_DIR and the other variables that bind git to its own repository,
   and a child git that inherits them reads that repository, not the one
   under review.

   Layer 0: a path in git's form, the worktree that holds the repo path, a
            changed path that touches a rule path, the files the PR
            changes, a link under the rule path or on the way to it
   Layer 1: a rule path relative to the worktree, the refusal when the
            rules hold a link or are reached through one
   Layer 2: the refusal when the PR changes its own rule source or could
            through a link, and the links check alone"
  (:require
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.string :as str]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.release-executor.interface :as release]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} git-path
  "`rel`, a relative path whose names this platform joins with
   `separator`, with git's `/` in its place, as `git diff` lists paths.
   On Windows the separator is a backslash."
  [separator rel]
  (str/replace (str rel) separator "/"))

(defn ^{:stratum 0} worktree-roots
  "The top of the git worktree that holds `repo-path`, as `[physical
   written]`: the review may run in a subdirectory of its checkout, and
   rules beside that subdirectory are still the PR's. `physical` has
   every link resolved. `written` is spelled from `repo-path`, and kept
   only when it resolves to `physical`, as `/var/x` does to
   `/private/var/x` on macOS: when `repo-path` is a link, `written` names
   another directory. Nil when `repo-path` is not a directory or git
   finds no worktree there."
  [repo-path]
  (when (fs/directory? repo-path)
    (let [{:keys [exit out]} (process/sh {:dir (str repo-path) :env (release/local-git-env)}
                                         "git" "rev-parse" "--show-cdup")
          up                 (str/trim out)]
      (when (zero? exit)
        (let [physical (str (fs/normalize (fs/path (fs/canonicalize repo-path) up)))
              written  (str (fs/normalize (fs/absolutize (fs/path repo-path up))))]
          [physical (when (= physical (str (fs/canonicalize written))) written)])))))

(defn ^{:stratum 0} fold
  "`path` as a case-insensitive filesystem, such as macOS's default,
   compares names: decomposed (NFD), then lower case, then upper and lower
   case again, so that a letter whose lower case is not ASCII folds too
   (macOS opens `ſtandards`, with a long s, as `standards`). Decomposing
   comes first because macOS opens a name in any canonically equivalent
   spelling, composed or not, with its marks in any order, and case can
   split such spellings (`ᾴ` and `α` + U+0345 + U+0301: U+0345's upper
   case is a letter). Lower case comes before upper so that two
   paths equal in lower case (`STRAẞE` and `straße`) fold alike. Case is
   folded in no locale's rules: in Turkish, `I` folds to a dotless `ı`.
   Folding more than the filesystem does only refuses more."
  [^String path]
  (let [lower #(.toLowerCase ^String % java.util.Locale/ROOT)
        nfd   (java.text.Normalizer/normalize path java.text.Normalizer$Form/NFD)]
    (lower (.toUpperCase ^String (lower nfd) java.util.Locale/ROOT))))

(defn ^{:stratum 0} changed-files
  "The paths the PR's own commits change, `git diff --name-only
   <base-ref>...HEAD` in `repo-path`: changes on the base after the PR
   branched are not the PR's. A rename lists its old path as well as its
   new one, a submodule re-pin is listed even when `.gitmodules` marks it
   `ignore = all`, and each path is read as git stores it, unquoted. The
   commits are read as stored too, as the review's checkout reads them.
   Nil when git fails."
  [repo-path base-ref]
  (let [{:keys [exit out]} (apply process/sh {:dir (str repo-path)
                                              :env (merge (release/local-git-env) release/pinned-object-env)}
                                  "git" (concat release/pinned-object-args
                                                ["diff" "--name-only" "--no-renames"
                                                 "--ignore-submodules=none" "-z" "--end-of-options"
                                                 (str base-ref "...HEAD") "--"]))]
    (when (zero? exit)
      (vec (remove empty? (str/split out #"\x00"))))))

(defn ^{:stratum 0} linked-descendant
  "The first path under `path` that is a link, or nil. A rule file or
   directory under the standards directory that links elsewhere lets the
   PR change the rules the review reads without changing the directory."
  [path]
  (some #(when (fs/sym-link? %) (str %)) (rest (file-seq (fs/file path)))))

(defn ^{:stratum 0} linked-ancestor
  "The first link inside `root`, a worktree's physical top, that reading
   `path` goes through, `path` itself included, or nil. With `rules ->
   selector -> strict`, a PR that repoints `selector` changes the rules
   without changing `rules` or a file the rules resolve to. Each name of
   `path` is resolved in turn, as the filesystem does; a link above the
   worktree, such as macOS's `/var`, is followed. A link's directory is
   compared by its real path, in the filesystem's own case. Nil after 40
   links, as in a loop, which the filesystem cannot read either."
  [root path]
  (let [path (fs/absolutize path)]
    (loop [dir (.getRoot path) names (map str (fs/components path)) hops 0]
      (when-let [[name & more] (when (< hops 40) (seq names))]
        (let [next (fs/path dir name)]
          (cond
            (= "." name)               (recur dir more hops)
            (= ".." name)              (recur (or (fs/parent dir) dir) more hops)
            (not (fs/sym-link? next))  (recur next more hops)
            (fs/starts-with? (fs/path (fs/canonicalize dir) name) root) (str next)
            :else (let [target (fs/read-link next)]
                    (recur (if (fs/absolute? target) (.getRoot target) dir)
                           (concat (map str (fs/components target)) more)
                           (inc hops)))))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} touches?
  "True when `changed`, a path git lists as changed, is `rel`, lies under
   it, or is a directory above it, which the PR may have replaced, such as
   with a link. Every path touches \"\", the repo root. Both are compared
   `fold`ed: on a case-insensitive filesystem, a PR's `Standards/x.mdc` or
   `ſtandards/x.mdc` is a file under `standards`."
  [rel changed]
  (let [rel     (fold rel)
        changed (fold changed)]
    (or (= "" rel)
        (= rel changed)
        (str/starts-with? changed (str rel "/"))
        (str/starts-with? rel (str changed "/")))))

(defn ^{:stratum 1} repo-relative
  "The forms of `path`, resolved against the working directory as the
   review reads it, relative to the worktree's `[physical written]` tops
   (`worktree-roots`), in git's form (`git-path`): as written, against
   `written`, and with links resolved, against `physical`, each kept when
   it lies in the worktree. \"\" stands for the worktree root. Empty when
   `path` lies outside it."
  [[physical written] path]
  (set (for [[top target] [[written (fs/normalize (fs/absolutize path))]
                           [physical (fs/canonicalize path)]]
             :when (and top (fs/starts-with? target top))]
         (git-path java.io.File/separator (fs/relativize top target)))))

(defn ^{:stratum 1} through-link-refusal
  "The `:invalid-input` anomaly when reading `path` goes through a link
   inside `root`, a worktree's physical top (`linked-ancestor`); nil
   otherwise."
  [root path]
  (when-let [link (linked-ancestor root path)]
    (anomaly/anomaly :invalid-input
                     (messages/t :pr/review-rules-through-link {:path path :link link})
                     {:rules path :link link})))

(defn ^{:stratum 1} linked-refusal
  "The `:invalid-input` anomaly when a file or directory under `path`
   is a link (`linked-descendant`), wherever `path` lies: it can point at
   a file the PR changes. Nil otherwise. A link back to `path` makes
   compiling the standards walk without end, so this runs first."
  [path]
  (when-let [link (linked-descendant path)]
    (anomaly/anomaly :invalid-input
                     (messages/t :pr/review-rules-linked {:path path :link link})
                     {:rules path :link link})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} pr-rules-refusal
  "The `:invalid-input` anomaly when the rules the review reads at `path`
   may be the PR's own. A link under `path` is refused wherever `path`
   lies (`linked-refusal`). In the git worktree that holds `repo-path`
   (`worktree-roots`), a change the PR makes to `path` or a directory
   above it is refused when `path` lies there, and so is a link that
   reading `path` goes through (`linked-ancestor`): the PR can repoint
   it. Rules read from elsewhere are not the PR's. When git cannot find
   that worktree, or cannot list the PR's changes against `base-ref`, the
   review cannot tell, so that is refused too. Nil otherwise, and for a
   nil `path`, as for a bundled pack with no file."
  [repo-path base-ref path]
  (when path
    (or (linked-refusal path)
        (if-let [roots (worktree-roots repo-path)]
          (or (when-let [rels (not-empty (repo-relative roots path))]
                (if-let [changed (changed-files (first roots) base-ref)]
                  (when-let [file (first (for [f changed rel rels :when (touches? rel f)] f))]
                    (anomaly/anomaly :invalid-input
                                     (messages/t :pr/review-rules-in-pr {:path path :file file})
                                     {:rules path :changed file}))
                  (anomaly/anomaly :invalid-input
                                   (messages/t :pr/review-changes-unknown {:path path :base base-ref})
                                   {:rules path :base-ref base-ref})))
              (through-link-refusal (first roots) path))
          (anomaly/anomaly :invalid-input
                           (messages/t :pr/review-repo-unknown {:repo repo-path :path path})
                           {:rules path :repo repo-path})))))

(defn ^{:stratum 2} link-refusal
  "The links half of `pr-rules-refusal`, for a check made before the
   PR's changes are known: the anomaly when a link lies under `path`, or
   reading `path` goes through a link in the git worktree that holds
   `repo-path`. A link is the only way a PR's tree reaches a device, such
   as `/dev/zero`, or a FIFO: git stores no other special file.
   Nil otherwise, for a nil `path`, and when git finds no worktree."
  [repo-path path]
  (when path
    (or (linked-refusal path)
        (when-let [[root] (worktree-roots repo-path)]
          (through-link-refusal root path)))))
