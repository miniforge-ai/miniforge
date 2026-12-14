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
(ns ai.miniforge.web-dashboard.views.delegated-actions-test
  "Server-rendered controls carry no inline handlers (javascript.mdc JS-004).
   Each names its handler with data-action and its arguments with data-*;
   app.js binds them through delegated listeners. Navigation is a link."
  (:require
   [ai.miniforge.web-dashboard.messages :as msg]
   [ai.miniforge.web-dashboard.views :as sut]
   [clojure.string :as str]
   [clojure.test :refer [are deftest is testing]]
   [hiccup2.core :as h]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private hostile-task
  "A task whose repository name would break out of a quoted attribute."
  {:id "task-1" :status :ready :repo "acme/\"><script>x</script>"
   :title "Wire actions" :train-id "train-1"})

(def ^{:stratum 0} ^:private train-fixture
  "A train with one PR ready to merge."
  {:train/id "train-1" :train/name "Release train" :train/status :open
   :train/prs [{:pr/number 12 :pr/repo "acme/app" :pr/title "Wire actions"
                :pr/status :approved :pr/ci-status :passed :pr/merge-order 1}]
   :train/ready-to-merge [12]})

(def ^{:stratum 0} ^:private evidence-fixture
  {:trains [{:train-name "Release train" :pr-count 1
             :has-evidence true :evidence-bundle-id "bundle-t"}]
   :workflows [{:workflow-name "Run" :status :completed
                :has-evidence true :evidence-bundle-id "bundle-w"}]})

(def ^{:stratum 0} ^:private stats-fixture
  {:workflows {:running 1 :total 2} :trains {:active 1} :health {:critical 0}})

(def ^{:stratum 0} ^:private running-workflow-fixture
  {:id "wf-1" :name "Run" :status :running})

(def ^{:stratum 0} ^:private modal-filters
  "One filter of each kind the filter modal renders."
  [{:filter/id :archived :filter/label "archived" :filter/type :bool}
   {:filter/id :title :filter/label "title" :filter/type :text}
   {:filter/id :entity-status :filter/label "entity-status" :filter/type :enum
    :filter/values [:ready :done]}
   {:filter/id :repository :filter/label "repository" :filter/type :enum
    :filter/values :dynamic}])

(defn- ^{:stratum 0} inline-handlers
  "Each on*= attribute in `html`: an event handler written into markup."
  [html]
  (re-seq #"\son[a-z]+=" html))

(defn- ^{:stratum 0} control-tag
  "The first opening tag in `html` whose data-action is `action` and that
   includes `fragment`, or nil."
  [html action fragment]
  (->> (re-seq (re-pattern (str "<[a-z]+ [^>]*data-action=\"" action "\"[^>]*>")) html)
       (filter #(str/includes? % fragment))
       first))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} rendered-surfaces
  "Each migrated surface, keyed by name, rendered to HTML."
  []
  (let [modal        (fn [scope]
                       (str (h/html (sut/filter-modal-fragment
                                     {:scope scope :facets {} :filters modal-filters}))))
        layout       (sut/layout :dashboard "Dashboard" [:div "Body"])
        stats        (str (sut/stats-fragment stats-fixture))
        fleet        (sut/fleet-view {:trains [train-fixture]})
        fleet-empty  (sut/fleet-view {:trains []})
        train-detail (sut/train-detail-view train-fixture)
        dag          (sut/dag-kanban-view {:tasks [hostile-task]})
        evidence     (sut/evidence-view evidence-fixture)
        workflow     (sut/workflow-detail-view running-workflow-fixture [])]
    {:layout       layout
     :stats        stats
     :fleet        fleet
     :fleet-empty  fleet-empty
     :train-detail train-detail
     :dag          dag
     :evidence     evidence
     :workflow     workflow
     :modal-local  (modal "local")
     :modal-global (modal "global")}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} rendered-surfaces-carry-no-inline-handlers
  (testing "given every migrated surface → no on*= attribute in the HTML"
    (doseq [[surface html] (rendered-surfaces)]
      (is (empty? (inline-handlers html)) (name surface)))))

(deftest ^{:stratum 2} controls-name-their-action-and-arguments
  (let [surfaces (rendered-surfaces)]
    (testing "given a rendered surface → each control carries its data-action and data-* arguments"
      (are [surface action fragment] (control-tag (surface surfaces) action fragment)
        :layout       "share-view"              "<button"
        :layout       "clear-filters"           "<button"
        :layout       "save-view"               "<button"
        :layout       "reload-page"             "<button"
        :layout       "switch-theme"            "id=\"theme-select\""
        :fleet        "fleet-add-repo"          "<button"
        :fleet        "fleet-discover-repos"    "<button"
        :fleet        "fleet-sync-prs"          "<button"
        :fleet        "follow-row-link"         "<tr class=\"train-row\""
        :fleet-empty  "fleet-discover-and-sync" "<button"
        :train-detail "train-action"            "data-train-action=\"merge-next\""
        :train-detail "train-action"            "data-train-id=\"train-1\""
        :workflow     "workflow-command"        "data-command=\"cancel\""
        :workflow     "workflow-command"        "data-workflow-id=\"wf-1\""
        :dag          "add-filter"              "data-filter-id=\"repository\""
        :modal-local  "toggle-filter"           "data-filter-id=\"archived\""
        :modal-local  "set-text-filter"         "data-filter-op=\":contains\""
        :modal-local  "set-text-filter"         "data-filter-op=\":=\""
        :modal-local  "close-filter-modal"      "aria-label="
        :modal-global "toggle-cloud-filter"     "data-filter-value=\":ready\""))))

(deftest ^{:stratum 2} navigation-renders-as-links
  (let [{:keys [fleet fleet-empty evidence stats]} (rendered-surfaces)]
    (testing "given a train row → its name links to the train (HTML-002)"
      (is (str/includes? fleet "<a class=\"train-row-link\" href=\"/train/train-1\">")))
    (testing "given Run workflow → a link to the workflows page"
      (is (str/includes? fleet "<a class=\"btn btn-primary btn-md\" href=\"/workflows\""))
      (is (str/includes? fleet-empty "<a class=\"btn btn-primary btn-md\" href=\"/workflows\"")))
    (testing "given an evidence bundle → a link to the bundle"
      (is (str/includes? evidence "<a class=\"btn btn-sm btn-ghost\" href=\"/api/evidence/bundle-t\">")))
    (testing "given a stat card with :href → the card is a link"
      (is (str/includes? stats "<a class=\"stat-card\" href=\"/workflows\">")))))

(deftest ^{:stratum 2} kanban-column-filter-is-a-keyboard-button
  (let [tag (control-tag (:dag (rendered-surfaces)) "add-filter" "data-filter-value=\"blocked\"")
        label (msg/t :dag/filter-by-status-title {:status "blocked"})]
    (testing "given the blocked column → its filter is a real button, so Tab and Enter reach it"
      (is (str/starts-with? tag "<button"))
      (is (str/includes? tag "type=\"button\"")))
    (testing "given the blocked column → the accessible name comes from the catalog"
      (is (str/includes? tag (str "aria-label=\"" label "\""))))
    (testing "given the blocked column → it adds the global entity-status filter"
      (is (str/includes? tag "data-filter-id=\"entity-status\"")))))

(deftest ^{:stratum 2} kanban-columns-read-in-sentence-case
  (testing "given each column → its name comes from the catalog in sentence case (UI-013)"
    (let [dag (:dag (rendered-surfaces))]
      (are [label-key] (str/includes? dag (str ">" (msg/t label-key) "</button>"))
        :dag/column-blocked :dag/column-ready :dag/column-running :dag/column-done)
      (is (not (re-find #">[A-Z]{3,}</button>" dag))))))

(deftest ^{:stratum 2} train-detail-refreshes-after-an-action
  (testing "given a train action succeeds → app.js fires refresh, and the detail reloads from its page"
    (let [html (:train-detail (rendered-surfaces))]
      (are [attr] (str/includes? html attr)
        "<div class=\"train-detail\""
        "hx-get=\"/train/train-1\""
        "hx-trigger=\"refresh from:body\""
        "hx-select=\".train-detail\""
        "hx-swap=\"outerHTML\"")))
  (testing "given the train page answers with an error → the reload swaps in the error, not nothing"
    (is (str/includes? (sut/train-detail-view {:error "Train not found"})
                       "<div class=\"train-detail\"><div class=\"error\">Train not found</div></div>"))))

(deftest ^{:stratum 2} irreversible-actions-ask-first
  (let [{:keys [train-detail workflow]} (rendered-surfaces)
        merge-next (control-tag train-detail "train-action" "data-train-action=\"merge-next\"")]
    (testing "given a ready PR → Merge Next names it in its confirmation and sends its number"
      (is (str/includes? merge-next "data-pr-number=\"12\""))
      (is (str/includes? merge-next
                         (str "data-confirm=\""
                              (str/replace (msg/t :fleet/merge-next-confirm
                                                  {:repo "acme/app" :number 12 :title "Wire actions"})
                                           "\"" "&quot;")
                              "\""))))
    (testing "given no PR is ready → no Merge Next, and a line says why"
      (let [html (sut/train-detail-view (dissoc train-fixture :train/ready-to-merge))]
        (is (not (str/includes? html "data-train-action=\"merge-next\"")))
        (is (str/includes? html (msg/t :fleet/merge-next-none-ready)))))
    (testing "given a running workflow → Cancel asks first; Pause does not"
      (is (str/includes? (control-tag workflow "workflow-command" "data-command=\"cancel\"")
                         (str "data-confirm=\"" (msg/t :workflow/cancel-confirm) "\"")))
      (is (not (str/includes? (control-tag workflow "workflow-command" "data-command=\"pause\"")
                              "data-confirm"))))))

(deftest ^{:stratum 2} data-attribute-values-are-escaped
  (testing "given a repository name with quotes and tags → the attribute stays one value"
    (is (control-tag (:dag (rendered-surfaces))
                     "add-filter"
                     "data-filter-value=\"acme/&quot;&gt;&lt;script&gt;"))))
