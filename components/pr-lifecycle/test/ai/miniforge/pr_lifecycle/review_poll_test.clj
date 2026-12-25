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
(ns ai.miniforge.pr-lifecycle.review-poll-test
  "Polls the review monitor against a stand-in for gh 2.102's answers."
  (:require
   [ai.miniforge.pr-lifecycle.fix-prompt :as fix-prompt]
   [ai.miniforge.pr-lifecycle.review-monitor :as sut]
   [babashka.process :as process]
   [cheshire.core :as json]
   [clojure.set :as set]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} login "miniforge-runner")

(defn ^{:stratum 0} review
  [id author association state body]
  {:id id :author {:login author} :authorAssociation association :state state
   :body body :submittedAt (str "2026-12-13T00:00:0" id "Z")})

(defn ^{:stratum 0} inline-comment
  [id author association body]
  {:id id :user {:login author} :author_association association :body body
   :created_at "2026-12-13T00:00:00Z" :path "src/a.clj" :line 7})

(defn ^{:stratum 0} texts [poll]
  (mapv (comp :comment/body :comment) (:actionable-comments poll)))

(defn ^{:stratum 0} event-types [poll]
  (mapv :event/type (:events poll)))

(defn ^{:stratum 0} fake-gh
  "gh over `pr`, an atom of {:decision :reviews :inline :issue :login}. A value
   that is a string is printed as it is; a nil one makes the call fail. A
   comment list is printed as one page.
   `gh pr view` fails, as gh does, when asked for a field it does not offer."
  [pr]
  (let [pr-view-fields #{"comments" "latestReviews" "reviewDecision" "reviewRequests" "reviews"}]
    (fn [_opts & args]
      (let [{:keys [decision reviews inline issue] gh-login :login} @pr
            command (str/join " " args)
            offered? (set/subset? (set (str/split (last args) #",")) pr-view-fields)
            view (if (coll? reviews) {:reviews reviews :reviewDecision decision} reviews)
            out (cond
                  (str/starts-with? command "gh pr view") (when offered? view)
                  (str/includes? command "/pulls/") (if (coll? inline) [inline] inline)
                  (str/includes? command "/issues/") (if (coll? issue) [issue] issue)
                  (str/starts-with? command "gh api user") gh-login)]
        (if (nil? out)
          {:exit 1 :out "" :err "gh failed"}
          {:exit 0 :out (if (string? out) out (json/generate-string out)) :err ""})))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} polls
  "Poll one monitor once for each of `states`, gh answering from that state."
  [states & opts]
  (let [pr (atom nil)
        monitor (apply sut/create-review-monitor "dag" "run" "task" 42 "/tmp" opts)
        defaults {:decision "" :reviews [] :inline [] :issue [] :login login}]
    (with-redefs [process/shell (fake-gh pr)]
      (mapv (fn [state]
              (reset! pr (merge defaults state))
              (sut/poll-review-status monitor nil))
            states))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} githubs-decision-approves-test
  (testing "given a PR GitHub counts as approved, by a reviewer whose association does not show write access → approved, and said once"
    (let [state {:decision "APPROVED" :reviews [(review 1 "ann" "CONTRIBUTOR" "APPROVED" "")]}
          [first-poll second-poll] (polls [state state])]
      (is (= [:approved [:pr/review-approved]] ((juxt :status event-types) first-poll)))
      (is (= [:approved []] ((juxt :status event-types) second-poll)))))
  (testing "given a trusted approval that GitHub says is not enough → not approved"
    (is (= :pending (:status (first (polls [{:decision "REVIEW_REQUIRED"
                                             :reviews [(review 1 "ann" "MEMBER" "APPROVED" "")]}]))))))
  (testing "given a base branch that requires no review → trusted approvals decide"
    (is (= [:approved :pending]
           (map (comp :status first polls)
                [[{:reviews [(review 1 "ann" "MEMBER" "APPROVED" "")]}]
                 [{:reviews [(review 1 "passer-by" "NONE" "APPROVED" "")]}]]))))
  (testing "given a policy of two approvals → the second must come from a trusted reviewer"
    (let [ann (review 1 "ann" "MEMBER" "APPROVED" "")]
      (is (= [:pending :pending :approved]
             (map :status (polls [{:decision "APPROVED" :reviews [ann]}
                                  {:decision "APPROVED" :reviews [ann (review 2 "passer-by" "NONE" "APPROVED" "")]}
                                  {:decision "APPROVED" :reviews [ann (review 2 "bob" "MEMBER" "APPROVED" "")]}]
                                 :required-approvals 2)))))))

(deftest ^{:stratum 2} a-request-for-changes-reaches-the-fix-once-test
  (testing "given changes requested → the review's text and its author's comments reach the fix, once, however worded"
    (let [state {:decision "CHANGES_REQUESTED"
                 :reviews [(review 1 "ann" "MEMBER" "CHANGES_REQUESTED" "Not yet.")]
                 :inline [(inline-comment 1 "ann" "MEMBER" "This leaks the handle.")]}
          [first-poll second-poll] (polls [state state])
          prompt (fix-prompt/build-fix-prompt {:fix/type :review-changes :fix/task-id "t"
                                               :fix/review-comments (:actionable-comments first-poll)})]
      (is (= [:changes-requested ["Not yet." "This leaks the handle."]] ((juxt :status texts) first-poll)))
      (is (= [:pr/review-changes-requested :pr/comment-actionable :pr/comment-actionable] (event-types first-poll)))
      (is (str/includes? prompt "- src/a.clj:7\n  This leaks the handle."))
      (is (= [:changes-requested [] []] ((juxt :status texts event-types) second-poll)))))
  (testing "given a comment that asked for nothing, whose author then requests changes → the fix gets it then"
    (let [inline [(inline-comment 1 "ann" "MEMBER" "This leaks the handle.")]]
      (is (= [[] ["This leaks the handle."]]
             (map texts (polls [{:inline inline}
                                {:inline inline :reviews [(review 1 "ann" "MEMBER" "CHANGES_REQUESTED" "")]}]))))))
  (testing "given approval of one part by someone who requests changes → the fix does not get it"
    (is (= ["Not yet."]
           (texts (first (polls [{:reviews [(review 1 "ann" "MEMBER" "CHANGES_REQUESTED" "Not yet.")]
                                  :inline [(inline-comment 1 "ann" "MEMBER" "LGTM")]}]))))))
  (testing "given a request GitHub counts, by a reviewer whose association does not show write access → the status says so, and nothing reaches the fix"
    (is (= [:changes-requested []]
           ((juxt :status texts)
            (first (polls [{:decision "CHANGES_REQUESTED"
                            :reviews [(review 1 "ann" "CONTRIBUTOR" "CHANGES_REQUESTED" "Please fix")]}])))))))

(deftest ^{:stratum 2} only-trusted-people-reach-the-fix-test
  (let [asks (fn [author association] (inline-comment 1 author association "Please fix this bug"))
        actionable (fn [state & opts] (texts (first (apply polls [state] opts))))]
    (testing "given a member asking for a change, in a comment or a review that takes no position → the fix gets it"
      (is (= ["Please fix this bug"] (actionable {:inline [(asks "ann" "MEMBER")]})))
      (is (= ["Please add a test"]
             (actionable {:reviews [(review 1 "ann" "MEMBER" "COMMENTED" "Please add a test")]}))))
    (testing "given a login the caller trusts → the fix gets its comment"
      (is (= ["Please fix this bug"]
             (actionable {:inline [(asks "passer-by" "NONE")]} :trusted-authors #{"passer-by"}))))
    (testing "given the same from a passer-by, a bot or miniforge's own login → it does not, even once that login requests changes"
      (doseq [[author association] [["passer-by" "NONE"] ["renovate[bot]" "MEMBER"] [login "OWNER"]]
              reviews [[] [(review 1 author association "CHANGES_REQUESTED" "Please fix")]]]
        (is (= [] (actionable {:inline [(asks author association)] :reviews reviews})) author)))
    (testing "given a passer-by who requests changes → neither status nor fix follows"
      (let [state {:reviews [(review 1 "passer-by" "NONE" "CHANGES_REQUESTED" "Please fix")]}]
        (is (= [:pending []] ((juxt :status texts) (first (polls [state])))))
        (testing "unless the caller trusts that login, even when GitHub approves"
          (doseq [decision ["" "APPROVED"]]
            (is (= [:changes-requested ["Please fix"]]
                   ((juxt :status texts)
                    (first (polls [(assoc state :decision decision)] :trusted-authors #{"passer-by"}))))
                decision)))))
    (testing "given the caller's :self-author → its comments are dropped, without asking gh who is signed in"
      (is (= [:pending []]
             ((juxt :status texts)
              (first (polls [{:inline [(asks "ann" "MEMBER")] :login nil}] :self-author "ann"))))))))

(deftest ^{:stratum 2} an-unreadable-pr-is-unknown-and-loses-nothing-test
  (let [state {:inline [(inline-comment 1 "ann" "MEMBER" "Please fix this bug")]}]
    (doseq [[what broken] {"reviews gh cannot read" {:reviews nil}
                           "reviews that are not JSON" {:reviews "<html>"}
                           "reviews with no list in them" {:reviews "{}"}
                           "inline comments gh cannot read" {:inline nil}
                           "conversation comments gh cannot read" {:issue nil}
                           "inline comments that are not JSON" {:inline "<html>"}
                           "inline comments cut short" {:inline "[[{\"id\": 1"}
                           "no login to ignore" {:login nil}}]
      (testing (str "given " what " → unknown, with no event, and the next poll returns the comment")
        (let [[failed read] (polls [(merge state broken) state])]
          (is (= [:unknown []] ((juxt :status event-types) failed)))
          (is (= ["Please fix this bug"] (texts read)))))))
  (testing "given a login gh gave once → later polls keep it"
    (is (= [:pending :pending] (map :status (polls [{} {:login nil}]))))))
