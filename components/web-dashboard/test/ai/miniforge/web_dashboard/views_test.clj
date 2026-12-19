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
(ns ai.miniforge.web-dashboard.views-test
  (:require
   [ai.miniforge.web-dashboard.messages :as messages]
   [ai.miniforge.web-dashboard.views :as sut]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} render-str
  [form]
  (str form))

(defn- ^{:stratum 0} script-tags
  "The opening `<script>` tags in `html`."
  [html]
  (re-seq #"<script[^>]*>" html))

(defn- ^{:stratum 0} module-script?
  [tag]
  (str/includes? tag "type=\"module\""))

(defn- ^{:stratum 0} script-src
  [tag]
  (second (re-find #"src=\"([^\"]+)\"" tag)))

(def ^{:stratum 0} ^:private hostile-catalog
  "Messages whose text would end a script element early, or move where it
   ends by opening an HTML comment, if not escaped."
  {"test/hostile" "</script><script>alert(1)</script>"
   "test/comment" "<!--<script>"})

(defn- ^{:stratum 0} messages-block-text
  "The raw text of the page's JSON message block, or nil."
  [html]
  (second (re-find #"(?s)<script id=\"miniforge-messages\" type=\"application/json\">(.*?)</script>" html)))

(deftest ^{:stratum 0} stats-fragment-shows-counts-without-trends
  (let [result (str (sut/stats-fragment {:workflows {:running 2 :total 5 :completed 3}
                                         :trains {:active 1}
                                         :health {:critical 4}}))]
    (testing "each card shows the measured count"
      (is (str/includes? result "<div class=\"stat-value\">2</div>"))
      (is (str/includes? result "<div class=\"stat-value\">5</div>"))
      (is (str/includes? result "<div class=\"stat-value\">1</div>"))
      (is (str/includes? result "<div class=\"stat-value\">4</div>")))
    (testing "no trend arrow: nothing compares the counts with an earlier window"
      (is (not (str/includes? result "stat-trend")))
      (is (not (re-find #"[↑↓→]" result))))))

(deftest ^{:stratum 0} risk-panel-title-names-what-it-scores
  (let [result (str (sut/risk-analysis-fragment {:summary {:high 0 :medium 0 :low 0}
                                                 :risks []}))]
    (is (str/includes? result ">PR train risk</h3>"))
    (is (not (str/includes? result "AI Risk")))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} messages-block-catalog
  "The catalog parsed from the page's JSON message block, or nil."
  [html]
  (some-> (messages-block-text html) json/parse-string))

(defn- ^{:stratum 1} module-script-srcs
  [html]
  (keep script-src (filter module-script? (script-tags html))))

(defn- ^{:stratum 1} classic-script-srcs
  [html]
  (keep script-src (remove module-script? (script-tags html))))

(deftest ^{:stratum 1} layout-renders-page-shell
  (let [result (render-str (sut/layout :dashboard "Dashboard" [:div "Inner body"]))]
    (testing "layout includes title and current pane marker"
      (is (str/includes? result "<title>Miniforge | Dashboard</title>"))
      (is (str/includes? result "data-current-pane=\"dashboard\"")))
    (testing "layout renders the shared shell"
      (is (str/includes? result "Global filters:"))
      ;; The shell shows no sample activity: the ticker of hardcoded
      ;; events is gone, and live events arrive as toasts and panels.
      (is (not (str/includes? result "event-banner")))
      (is (not (str/includes? result "PRs merged")))
      (is (str/includes? result "data-action=\"share-view\""))
      ;; Theme picker is now a `<select>` driving `switchTheme(value)`,
      ;; replacing the prior single-button cycleTheme() control.
      (is (str/includes? result "id=\"theme-select\""))
      (is (str/includes? result "data-action=\"switch-theme\"")))
    (testing "layout renders supplied body content"
      (is (str/includes? result "Inner body")))))

(deftest ^{:stratum 1} layout-escapes-text-content
  (testing "markup in a title or body text renders as text, not as tags"
    (let [result (render-str (sut/layout :dashboard "<b>Title</b>"
                                         [:div "<script>alert(1)</script>"]))]
      (is (not (str/includes? result "<script>alert(1)</script>")))
      (is (str/includes? result "&lt;script&gt;alert(1)&lt;/script&gt;"))
      (is (not (str/includes? result "<b>Title</b>"))))))

(deftest ^{:stratum 1} layout-offers-the-four-miniforge-themes
  (let [result (render-str (sut/layout :dashboard "Dashboard" [:div "Body"]))
        values (map second (re-seq #"<option value=\"([^\"]+)\"" result))]
    (testing "Auto first, then Light, Dark and High contrast, labelled from the catalog"
      (is (= ["auto" "light" "dark" "high-contrast"] values))
      (is (str/includes? result "<option value=\"high-contrast\">High contrast</option>")))
    (testing "no Thesium palette id is offered"
      (is (not (re-find #"aurora|warm_|cool_|royal_" result))))))

(deftest ^{:stratum 1} layout-starts-the-connection-status-as-connecting
  (testing "the page claims no connection until app.js has opened the socket"
    (let [result (render-str (sut/layout :dashboard "Dashboard" [:div "Body"]))]
      (is (str/includes? result "<span class=\"status-dot connecting\" id=\"ws-indicator\">"))
      (is (str/includes? result ">Connecting…</span>"))
      (is (not (str/includes? result ">Connected</span>"))))))

(deftest ^{:stratum 1} layout-marks-active-nav-item
  (let [result (render-str (sut/layout :fleet "PR fleet" [:div "Fleet body"]))]
    (is (str/includes? result "class=\"nav-item active\" href=\"/fleet\""))
    (is (not (str/includes? result "href=\"/\" class=\"active\"")))))

(deftest ^{:stratum 1} detail-pages-mark-the-pane-of-their-list
  (testing "a train detail is under PR fleet, a workflow detail under Workflows"
    (doseq [[html pane href]
            [[(sut/train-detail-view {:train/id (random-uuid) :train/name "Release"
                                      :train/prs [] :train/ready-to-merge []})
              "fleet" "/fleet"]
             [(sut/workflow-detail-view {:id "wf-1" :name "Run" :status :running} [])
              "workflows" "/workflows"]]]
      (let [result (render-str html)]
        (is (str/includes? result (str "data-current-pane=\"" pane "\"")))
        (is (str/includes? result (str "class=\"nav-item active\" href=\"" href "\"")))
        (is (not (str/includes? result "class=\"nav-item active\" href=\"/dag\""))))))
  (testing "a detail page that failed to load stays in its list's pane"
    (is (str/includes? (render-str (sut/train-detail-view {:error "Train not found"}))
                       "data-current-pane=\"fleet\""))
    (is (str/includes? (render-str (sut/workflow-detail-view {:error "Not found"} []))
                       "data-current-pane=\"workflows\""))))

(deftest ^{:stratum 1} layout-banner-carries-no-tagline-or-emoji-labels
  (let [result (render-str (sut/layout :dashboard "Dashboard" [:div "Body"]))]
    (testing "the logo stands alone, without a slogan"
      (is (str/includes? result "alt=\"Miniforge\""))
      (is (not (str/includes? result "logo-tagline"))))
    (testing "banner controls are labelled in plain sentence-case text"
      (is (str/includes? result ">Share</button>"))
      (is (str/includes? result ">Refresh</button>"))
      (is (str/includes? result ">Save view</button>"))
      (is (str/includes? result ">Theme</label>"))
      (is (not (re-find #"[🔗◐↻💾]" result))))))

(deftest ^{:stratum 1} evidence-empty-state-is-text-only
  (let [result (render-str (sut/layout :evidence "Evidence" (sut/evidence-list-fragment {})))]
    (is (str/includes? result "No evidence bundles yet"))
    (is (not (str/includes? result "empty-icon")))
    (is (not (str/includes? result ">§<")))))

(deftest ^{:stratum 1} layout-applies-the-stored-theme-before-the-body
  (let [result (render-str (sut/layout :dashboard "Dashboard" [:div "Body"]))
        boot   (str/index-of result "src=\"/js/theme-boot.js\"")]
    (testing "theme-boot.js is an async, render-blocking module in <head>, ahead of the stylesheet and the body"
      (is (re-find #"<script[^>]*async[^>]*blocking=\"render\"[^>]*src=\"/js/theme-boot.js\"" result))
      (is (some? boot))
      (is (< boot (str/index-of result "/css/app.css") (str/index-of result "<body"))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} layout-carries-the-catalog-as-a-json-data-block
  (let [result (render-str (sut/layout :dashboard "Dashboard" [:div "Body"]))]
    (testing "i18n.js reads the whole catalog from a data block the browser does not run"
      (is (= (messages/all-as-json-map) (messages-block-catalog result))))
    (testing "no inline script assigns the catalog to a global"
      (is (not (str/includes? result "MINIFORGE_MESSAGES"))))))

(deftest ^{:stratum 2} layout-escapes-a-closing-tag-inside-the-catalog
  (with-redefs [messages/all-as-json-map (constantly hostile-catalog)]
    (let [result (render-str (sut/layout :dashboard "Dashboard" [:div "Body"]))]
      (testing "the block keeps the whole catalog: no message ends it early"
        (is (= hostile-catalog (messages-block-catalog result))))
      (testing "no `<` is left in the block, so no value can close it or open a comment"
        (is (not (str/includes? (messages-block-text result) "<")))))))

(deftest ^{:stratum 2} layout-loads-app-js-as-the-module-entry
  (let [result (render-str (sut/layout :dashboard "Dashboard" [:div "Body"]))]
    (testing "the module scripts are app.js, which imports i18n.js and the filter modules, and theme-boot.js"
      (is (= #{"/js/theme-boot.js" "/js/app.js"} (set (module-script-srcs result)))))
    (testing "only the vendored htmx script loads as a classic script"
      (is (= #{"/js/htmx.min.js"} (set (classic-script-srcs result)))))))
