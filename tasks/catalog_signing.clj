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
(ns catalog-signing
  "Create GitHub-signed commits on a temporary ref. Never execute code in the reviewed tree."
  (:require [babashka.process :as process]
            [cheshire.core :as json]
            [clojure.string :as str])
  (:import [java.util Base64]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} repository "miniforge-ai/miniforge")

(def ^{:stratum 0} state-branch "oss-catalog-state")

(def ^{:stratum 0} deleted (apply str (repeat 40 "0")))

(def ^{:stratum 0} batch-bytes 7000000)

(def ^{:stratum 0} batch-files 80)

(def ^{:stratum 0} create-mutation
  "mutation($input: CreateCommitOnBranchInput!) { createCommitOnBranch(input: $input) { commit { oid } } }")

(def ^{:stratum 0} signature-query
  "query($oid: GitObjectID!) { repository(owner:\"miniforge-ai\", name:\"miniforge\") {
     object(oid:$oid) { ... on Commit { signature { wasSignedByGitHub } } } } }")

(defn ^{:stratum 0} require! [condition reason]
  (when-not condition (throw (ex-info (str reason) {}))))

(defn ^{:stratum 0} oid [s]
  (if (and (string? s) (re-matches #"[a-f0-9]{40}" s)) s (throw (ex-info (str :catalog/invalid-oid) {}))))

(defn ^{:stratum 0} git! [dir & args]
  (str/trim-newline (:out (apply process/shell {:dir dir :out :string :err :string} "git" args))))

(defn ^{:stratum 0} blob! [dir sha]
  (let [bytes (:out (process/shell {:dir dir :out :bytes :err :string} "git" "cat-file" "blob" sha))]
    (.encodeToString (Base64/getEncoder) bytes)))

(defn ^{:stratum 0} api! [resource body]
  (let [payload (when (map? body) (json/generate-string body))
        args (cond payload ["--input" "-"] (= :delete body) ["--method" "DELETE"] :else [])
        opts (cond-> {:out :string :err :string} payload (assoc :in payload))
        out (:out (apply process/shell opts "gh" "api" "--hostname" "github.com" (name resource) args))]
    (when (seq out) (json/parse-string out true))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} app-slug [environment]
  (let [slug (get environment "OSS_CATALOG_APP_SLUG")]
    (require! (and (= repository (get environment "GITHUB_REPOSITORY"))
                   (not (str/blank? (get environment "GH_TOKEN"))) (not (str/blank? slug))) :catalog/missing-app)
    slug))

(defn ^{:stratum 1} changes! [dir parent tree state?]
  (let [raw (git! dir "diff-tree" "-r" "--no-renames" "--no-abbrev" "--no-commit-id" "--raw" "-z" parent tree)
        fields (str/split raw #"\u0000")]
    (require! (and (seq raw) (even? (count fields))) :catalog/invalid-diff)
    (mapv (fn [[header path]]
            (let [[old mode _ sha status] (str/split (subs header 1) #" ")]
              (require! (and (every? #{"000000" "100644"} [old mode]) (#{"A" "M" "D"} status))
                        :catalog/unsupported-file)
              (when state?
                (require! (or (= path "products/miniforge/implementations.json")
                              (re-find #"^(cache|history|site)/" path)) :catalog/unexpected-state-path))
              [path (oid sha)]))
          (partition 2 fields))))

(defn ^{:stratum 1} batches! [dir diff state?]
  (if-not state? [diff]
          (loop [[[path sha :as item] & more] diff batch [] size 0 done []]
            (if-not path (conj done batch)
                    (let [length (if (= deleted sha) 0 (parse-long (git! dir "cat-file" "-s" sha)))]
                      (if (and (seq batch) (or (> (+ size length) batch-bytes) (>= (count batch) batch-files)))
                        (recur more [item] length (conj done batch))
                        (recur more (conj batch item) (+ size length) done)))))))

(defn ^{:stratum 1} published-head! [dir]
  (let [branch (git! dir "branch" "--show-current")
        ref (str "refs/heads/" branch)]
    (require! (not (contains? #{"" "main" state-branch} branch)) :catalog/unexpected-branch)
    (let [remote (git! dir "ls-remote" "--refs" "origin" ref)]
      (when (seq remote)
        (let [[sha name] (str/split remote #"\t" 2)]
          (require! (= ref name) :catalog/wrong-remote-branch)
          (oid sha))))))

(defn ^{:stratum 1} inputs! [dir head [mode first-arg reviewed checkpoint]]
  (case mode
    "candidate" (let [parent (oid first-arg)]
                  (require! (and (= head reviewed)
                                 (= (str head " " parent) (git! dir "rev-list" "--parents" "-1" head)))
                            :catalog/unexpected-candidate)
                  [parent (oid (git! dir "rev-parse" "HEAD^{tree}")) (git! dir "log" "-1" "--format=%B" head) checkpoint])
    "state" (do (require! (= state-branch (git! dir "branch" "--show-current")) :catalog/wrong-state-branch)
                [head (oid (git! dir "write-tree")) first-arg nil])))

(defn ^{:stratum 1} create! [dir branch parent message batch]
  (let [[title body] (str/split message #"\n" 2)
        files (reduce (fn [files [path sha]]
                        (if (= deleted sha)
                          (update files :deletions conj {:path path})
                          (update files :additions conj {:path path :contents (blob! dir sha)})))
                      {:additions [] :deletions []} batch)
        input {:branch {:repositoryNameWithOwner repository :branchName branch}
               :expectedHeadOid parent :message {:headline title :body (str/trim (or body ""))} :fileChanges files}
        response (api! :graphql {:query create-mutation :variables {:input input}})]
    (oid (get-in response [:data :createCommitOnBranch :commit :oid]))))

(defn ^{:stratum 1} verified-tree! [dir slug parent sha]
  (let [commit (api! (str "repos/" repository "/commits/" sha "?per_page=1") nil)
        tree (oid (get-in commit [:commit :tree :sha]))
        verification (get-in commit [:commit :verification])]
    (require! (and (true? (:verified verification)) (= "valid" (:reason verification))
                   (= "Bot" (get-in commit [:author :type]))
                   (= (str slug "[bot]") (get-in commit [:author :login]))
                   (= "web-flow" (get-in commit [:committer :login]))) :catalog/untrusted-signature)
    (require! (and (= sha (:sha commit)) (= [parent] (mapv :sha (:parents commit)))) :catalog/wrong-parent)
    (require! (true? (get-in (api! :graphql {:query signature-query :variables {:oid sha}})
                             [:data :repository :object :signature :wasSignedByGitHub])) :catalog/not-github-signed)
    (git! dir "fetch" "--no-tags" "origin" sha)
    (require! (= (str sha " " tree " " parent) (git! dir "show" "-s" "--format=%H %T %P" "FETCH_HEAD"))
              :catalog/wrong-fetched-commit)
    tree))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} sign! [dir args environment]
  (let [slug (app-slug environment)
        head (oid (git! dir "rev-parse" "HEAD"))
        [parent tree message checkpoint] (inputs! dir head args)
        state? (= "state" (first args))
        diff (changes! dir parent tree state?)
        existing (when-not state? (published-head! dir))
        recorded (when (seq checkpoint) (oid checkpoint))
        branch (str "mf/catalog-signing-" (random-uuid))
        api-root (str "repos/" repository "/git/")
        ref (str "refs/heads/" branch)]
    (require! (not (str/blank? message)) :catalog/empty-message)
    (require! (or (nil? existing) (= existing recorded)) :catalog/unrecorded-head)
    (if recorded
      (do (require! (= tree (verified-tree! dir slug parent recorded)) :catalog/different-tree)
          (git! dir "update-ref" "HEAD" recorded head)
          recorded)
      (do
        (api! (str api-root "refs") {:ref ref :sha parent})
        (let [step (fn [[base _] batch]
                     (let [sha (create! dir branch base message batch)
                           remote (verified-tree! dir slug base sha)]
                       (require! (= batch (changes! dir base remote state?)) :catalog/different-changes)
                       [sha remote]))
              [sha remote] (try (reduce step [parent nil] (batches! dir diff state?))
                                (finally (api! (str api-root ref) :delete)))]
          (require! (= tree remote) :catalog/different-tree)
          (git! dir "update-ref" "HEAD" sha head)
          sha)))))
