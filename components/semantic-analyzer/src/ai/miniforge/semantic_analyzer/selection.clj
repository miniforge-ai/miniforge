;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0
(ns ai.miniforge.semantic-analyzer.selection
  "What the analyzer judges: which rules need an LLM at all, and which
   files are in a rule's path scope and small enough to send.

   A rule's path scope is `policy-pack/path-in-scope?`, the test the
   workflow gate applies through `filter-applicable-rules`. A second glob
   implementation here would judge a different file set than the gate
   counts: java.nio's `**/*` skips root-level files, so a rule with no
   globs was reported passed for a root file nobody judged.

   Layer 0: behavioral-rule filtering, path scope, path relativization,
     size predicates
   Layer 1: the per-file judgeability predicates (over Layer 0)
   Layer 2: repo file selection for one rule (over Layer 1)"
  (:require
   [ai.miniforge.policy-pack.interface :as policy-pack]
   [ai.miniforge.semantic-analyzer.limits :as limits]
   [clojure.java.io :as io]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} behavioral-rules
  "Filter rules to those with :rule/knowledge-content (behavioral/semantic rules).
   These are the rules that need LLM analysis, not mechanical scanning."
  [pack-rules]
  (filterv :rule/knowledge-content pack-rules))

(defn ^{:stratum 0} in-rule-scope?
  "True when `file-path` is inside `rule`'s path scope: it matches one of the
   rule's `:file-globs` (every path does when there are none) and none of its
   `:exclude-globs`."
  [rule file-path]
  (policy-pack/path-in-scope? (get rule :rule/applies-to) file-path))

(defn ^{:stratum 0} relativize
  "The '/'-delimited path of a file relative to a root directory, the form
   `policy-pack/path-in-scope?` matches on every platform."
  [repo-path f]
  (str/join "/" (map str (.relativize (.toPath (io/file repo-path)) (.toPath f)))))

(defn- ^{:stratum 0} under-size-limit?
  "True when a file is under the max size limit."
  [f]
  (< (.length f) limits/max-file-size-bytes))

(defn ^{:stratum 0} file-under-size-limit?
  "True when an in-memory file's content is under the byte size limit. Uses `<`
   to match the repo-scan path's `under-size-limit?` (a file exactly at the
   limit is excluded by both)."
  [content]
  (< (count (.getBytes ^String content "UTF-8")) limits/max-file-size-bytes))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} judgeable-file?
  "True when a changed-file entry has the string path/content shape the judge
   needs and is under the size limit."
  [{:keys [path content]}]
  (and (string? path) (string? content) (file-under-size-limit? content)))

(defn ^{:stratum 1} select-files-for-rule
  "Select files from repo that are in the rule's path scope. Limits to
   max-files-per-rule, skips files over max-file-size-bytes."
  [repo-path rule]
  (->> (file-seq (io/file repo-path))
       (filter #(.isFile %))
       (filter under-size-limit?)
       (filter #(in-rule-scope? rule (relativize repo-path %)))
       (take limits/max-files-per-rule)))
