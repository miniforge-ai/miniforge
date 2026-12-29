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
(ns catalog-signing-test
  "Exercise Git object and GitHub API boundaries offline."
  (:require [catalog-signing :as sign]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} base (apply str (repeat 40 "a")))

(def ^{:stratum 0} head (apply str (repeat 40 "b")))

(def ^{:stratum 0} tree (apply str (repeat 40 "c")))

(def ^{:stratum 0} signed (apply str (repeat 40 "d")))

(def ^{:stratum 0} environment {"GH_TOKEN" "fixture" "GITHUB_REPOSITORY" sign/repository "OSS_CATALOG_APP_SLUG" "app"})

(deftest ^{:stratum 0} only-state-is-batched-with-an-oversized-file-sent-alone
  (let [items [["a" "3"] ["b" "4"] ["old" sign/deleted] ["c" "1"] ["d" "8"] ["e" "2"]]]
    (with-redefs [sign/batch-bytes 7 sign/git! (fn [_ _ _ sha] sha)]
      (is (= [(subvec items 0 3) [(items 3)] [(items 4)] [(items 5)]] (sign/batches! "." items true)))
      (with-redefs [sign/batch-files 1]
        (is (= (mapv vector items) (sign/batches! "." items true)))
        (is (= [items] (sign/batches! "." items false)))))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} diff [["site/file name" head] ["cache/old" sign/deleted]])

(deftest ^{:stratum 1} credentials-and-checkout-are-required-before-signing
  (doseq [key (keys environment)]
    (is (thrown? Exception (sign/sign! "." ["state" "test"] (dissoc environment key)))))
  (with-redefs [sign/git! (constantly "main")]
    (is (thrown? Exception (sign/inputs! "." head ["state" "test"])))
    (is (thrown? Exception (sign/inputs! "." head ["candidate" base tree])))
    (is (thrown? Exception (sign/published-head! "."))))
  (with-redefs [sign/git! (constantly (str head " " base " " signed))]
    (is (thrown? Exception (sign/inputs! "." head ["candidate" base head])))))

(deftest ^{:stratum 1} signature-identities-parent-and-fetched-object-must-all-match
  (let [commit {:sha signed :parents [{:sha base}] :author {:login "app[bot]" :type "Bot"}
                :committer {:login "web-flow"} :commit {:tree {:sha tree} :verification {:verified true :reason "valid"}}}
        proof {:data {:repository {:object {:signature {:wasSignedByGitHub true}}}}}
        verify (fn [row response fetched]
                 (with-redefs [sign/api! (fn [resource _] (if (= :graphql resource) response row))
                               sign/git! (constantly fetched)]
                   (sign/verified-tree! "." "app" base signed)))
        expected (str signed " " tree " " base)]
    (is (= tree (verify commit proof expected)))
    (doseq [[path value] [[[:author] nil] [[:author :type] "User"] [[:author :login] "other[bot]"]
                          [[:committer :login] "human"] [[:committer] nil] [[:sha] base] [[:parents] []]
                          [[:parents] [{:sha base} {:sha head}]] [[:commit :verification :verified] false]
                          [[:commit :verification :reason] "unsigned"]]]
      (is (thrown? Exception (verify (assoc-in commit path value) proof expected))))
    (is (thrown? Exception (verify commit {} expected)))
    (is (thrown? Exception (verify commit proof "moved")))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} raw-paths-and-file-modes
  (let [nul (char 0)
        raw (fn [mode path] (str ":000000 " mode " " sign/deleted " " head " A" nul path nul
                                 ":100644 000000 " head " " sign/deleted " D" nul "cache/old" nul))]
    (with-redefs [sign/git! (constantly (raw "100644" "site/file name"))]
      (is (= diff (sign/changes! "." base tree true))))
    (doseq [invalid ["" (raw "120000" "site/link") (raw "100755" "site/tool") (raw "100644" "other/file")]]
      (with-redefs [sign/git! (constantly invalid)]
        (is (thrown? Exception (sign/changes! "." base tree true)))))))

(deftest ^{:stratum 2} mutation-binds-the-parent-and-exact-file-changes
  (with-redefs [sign/blob! (fn [_ sha] (is (= head sha)) "/w==")
                sign/api! (fn [resource body]
                            (is (= :graphql resource))
                            (is (= {:branch {:repositoryNameWithOwner sign/repository :branchName "temp"}
                                    :expectedHeadOid base :message {:headline "title" :body "body"}
                                    :fileChanges {:additions [{:path "site/file name" :contents "/w=="}]
                                                  :deletions [{:path "cache/old"}]}}
                                   (get-in body [:variables :input])))
                            {:data {:createCommitOnBranch {:commit {:oid signed}}}})]
    (is (= signed (sign/create! "." "temp" base "title\n\nbody" diff)))))

(deftest ^{:stratum 2} candidate-replay-requires-the-exact-checkpoint-and-tree
  (let [events (atom [])
        args ["candidate" base head signed]]
    (with-redefs [sign/git! (fn [_ cmd & more]
                              (case cmd
                                "branch" "mf/example"
                                "ls-remote" (str signed "\trefs/heads/mf/example")
                                "rev-parse" (if (= ["HEAD"] more) head tree)
                                "rev-list" (str head " " base)
                                "log" "candidate"
                                "update-ref" (swap! events conj more)))
                  sign/changes! (constantly diff)
                  sign/verified-tree! (fn [_ _ parent sha] (is (= [base signed] [parent sha])) tree)]
      (doseq [checkpoint [nil head]]
        (is (thrown? Exception (sign/sign! "." (assoc args 3 checkpoint) environment))))
      (with-redefs [sign/verified-tree! (constantly head)]
        (is (thrown? Exception (sign/sign! "." args environment))))
      (is (= signed (sign/sign! "." args environment)))
      (is (= [["HEAD" signed head]] @events))
      (reset! events [])
      (with-redefs [sign/published-head! (constantly nil)
                    sign/api! (fn [& _] (throw (ex-info "Unexpected mutation" {})))]
        (is (thrown-with-msg? Exception #"invalid-oid" (sign/sign! "." (assoc args 3 "invalid") environment)))
        (with-redefs [sign/verified-tree! (fn [& _] (throw (ex-info "Missing commit" {})))]
          (is (thrown-with-msg? Exception #"Missing commit" (sign/sign! "." args environment))))
        (with-redefs [sign/verified-tree! (constantly head)]
          (is (thrown-with-msg? Exception #"different-tree" (sign/sign! "." args environment))))
        (is (empty? @events))
        (is (= signed (sign/sign! "." args environment)))
        (is (= [["HEAD" signed head]] @events)))
      (reset! events [])
      (with-redefs [sign/published-head! (constantly nil)
                    sign/api! (fn [_ body] (swap! events conj (if (= :delete body) :removed :created)))
                    sign/create! (fn [& _] (swap! events conj :signed) signed)]
        (is (= signed (sign/sign! "." (assoc args 3 "") environment)))
        (is (= [:created :signed :removed ["HEAD" signed head]] @events))))))

(deftest ^{:stratum 2} state-checks-each-batch-and-removes-its-ref-on-failure
  (doseq [fault [nil :batch :tree :signature]]
    (let [events (atom [])]
      (with-redefs [sign/git! (fn [_ cmd & more]
                                (case cmd
                                  "rev-parse" base "branch" sign/state-branch "write-tree" tree
                                  "update-ref" (swap! events conj more)))
                    sign/api! (fn [endpoint body] (swap! events conj [endpoint body]))
                    sign/changes! (fn [_ parent target _]
                                    (cond (= target tree) (if (= parent base) diff [(second diff)])
                                          (= fault :batch) []
                                          (= parent base) [(first diff)]
                                          :else [(second diff)]))
                    sign/batches! (fn [_ changes _] (mapv vector changes))
                    sign/create! (fn [_ _ parent _ _] (if (= parent base) head signed))
                    sign/verified-tree! (fn [_ _ parent sha]
                                          (when (= fault :signature) (throw (ex-info "Unsigned" {})))
                                          (if (= parent base) head (do (is (= sha signed)) (if (= fault :tree) head tree))))]
        (if fault
          (is (thrown? Exception (sign/sign! "." ["state" "message"] environment)))
          (is (= signed (sign/sign! "." ["state" "message"] environment))))
        (let [ref (get-in @events [0 1 :ref])]
          (is (= ["repos/miniforge-ai/miniforge/git/refs" {:ref ref :sha base}] (first @events)))
          (is (= [(str "repos/miniforge-ai/miniforge/git/" ref) :delete] (second @events)))
          (is (= (if fault [] [["HEAD" signed base]]) (drop 2 @events))))))))
