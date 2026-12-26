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
(ns ai.miniforge.sandbox-admin.action-test
  "Changing environments and the evidence behind them, over the in-memory v1 service."
  (:require
   [ai.miniforge.sandbox-admin.browser :as browser]
   [ai.miniforge.sandbox-admin.interface :as portal]
   [ai.miniforge.sandbox-admin.rules :as rules]
   [ai.miniforge.sandbox-admin.samples :as samples]
   [ai.miniforge.sandbox-admin.service :as service]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} env-with [& changes] (apply assoc samples/environment changes))

(deftest ^{:stratum 0} release-needs-the-name
  (let [[store app] (browser/opened samples/environment)
        fields (browser/hidden-fields (browser/visit app "/environments/env-1/destroy"))
        wrong (browser/send! app "/environments/env-1/destroy" (assoc fields :confirmName "checkout"))]
    (is (= 400 (:status wrong)))
    (is (browser/shows? wrong "Nothing was sent"))
    (is (empty? (browser/changes store)))
    (is (= (dissoc fields :csrf) (dissoc (browser/hidden-fields wrong) :csrf)) "the second try is the same request")
    (is (= 303 (:status (browser/send! app "/environments/env-1/destroy" (assoc (browser/hidden-fields wrong) :confirmName "checkout-fix")))))
    (is (= {:version "1.0" :expectedRevision 7 :arguments {:confirm true}} (:body (first (browser/changes store)))))))

(deftest ^{:stratum 0} a-release-retried-after-it-worked-shows-its-operation
  (let [[store app] (browser/opened samples/environment)
        uri "/environments/env-1/destroy"
        fields (assoc (browser/hidden-fields (browser/visit app uri)) :confirmName "checkout-fix")
        first-reply (browser/send! app uri fields)]
    (swap! store update :environments dissoc "env-1")
    (is (= first-reply (browser/send! app uri fields)))
    (is (= 1 (count (:operations @store))))))

(deftest ^{:stratum 0} fenced-verbs-send-the-reviewed-lease
  (doseq [[verb extra arguments] [["reset" {} {:confirm true}] ["clone" {:destinationProject "p-apollo"} {:destinationProject "p-apollo"}]
                                  ["preview" {:lifetimeMinutes 30} {:lifetimeSeconds 1800}]]]
    (testing verb
      (let [[store app] (browser/opened samples/environment)
            uri (str "/environments/env-1/" verb)
            fields (merge (browser/hidden-fields (browser/visit app uri)) extra)]
        (is (empty? (browser/changes store)) "opening the confirmation changes nothing")
        (is (= 303 (:status (browser/send! app uri fields))))
        (is (= {:version "1.0" :expectedRevision 7 :leaseId "lease-1" :leaseGeneration 3 :arguments arguments}
               (:body (first (browser/changes store)))))))))

(deftest ^{:stratum 0} a-newer-lease-is-never-adopted
  (let [[store app] (browser/opened samples/environment)
        fields (browser/hidden-fields (browser/visit app "/environments/env-1/reset"))]
    (swap! store update-in [:environments "env-1"] assoc :leaseGeneration 4)
    (let [page (browser/send! app "/environments/env-1/reset" fields)]
      (is (= 409 (:status page)))
      (is (browser/shows? page "Changed since you reviewed it"))
      (is (not (browser/shows? page "Send again")))
      (is (empty? (:operations @store))))))

(deftest ^{:stratum 0} a-lost-reply-is-retried-with-the-same-key
  (let [[store app] (browser/opened samples/environment)
        fields (browser/hidden-fields (browser/visit app "/environments/env-1/reset"))]
    (swap! store assoc :lost-reply true)
    (let [lost (browser/send! app "/environments/env-1/reset" fields)]
      (is (= 503 (:status lost)))
      (is (browser/shows? lost "may have been accepted")))
    (swap! store assoc :outage true)
    (is (= (dissoc fields :csrf) (dissoc (browser/hidden-fields (browser/send! app "/environments/env-1/reset" fields)) :csrf))
        "the request survives a second outage")
    (swap! store dissoc :outage :lost-reply)
    (let [again (browser/send! app "/environments/env-1/reset" fields)]
      (is (= 303 (:status again)))
      (is (= 1 (count (:operations @store)))))))

(deftest ^{:stratum 0} withdrawing-a-preview-ends-its-link
  (let [[store app] (browser/opened samples/environment)
        uri "/environments/env-1/revoke-preview"]
    (is (browser/shows? (browser/visit app "/environments/env-1") "https://pv-1.preview.test/"))
    (is (= 404 (:status (browser/visit app (str uri "?preview=pv-other")))))
    (is (= 303 (:status (browser/send! app uri (browser/hidden-fields (browser/visit app (str uri "?preview=pv-1")))))))
    (is (= {:previewId "pv-1"} (get-in (first (browser/changes store)) [:body :arguments])))
    (let [page (browser/visit app "/environments/env-1")]
      (is (not (browser/shows? page "https://pv-1.preview.test/")))
      (is (browser/shows? page "Access withdrawn")))))

(deftest ^{:stratum 0} malformed-forms-reach-no-service
  (let [[store app] (browser/opened samples/environment)
        [fields preview] (map #(browser/hidden-fields (browser/visit app (str "/environments/env-1/" %))) ["reset" "preview"])]
    (doseq [bad [(dissoc fields :leaseId) (assoc fields :key "bad key") (assoc fields :expectedRevision "x")]]
      (is (= 400 (:status (browser/send! app "/environments/env-1/reset" bad)))))
    (doseq [minutes ["0" "10081" "soon"]]
      (let [page (browser/send! app "/environments/env-1/preview" (assoc preview :lifetimeMinutes minutes))]
        (is (= 400 (:status page)))
        (is (browser/shows? page "from 1 to 10080") minutes)))
    (doseq [limit [nil "0" "x" "99999999999999999999"]]
      (is (= 400 (:status (browser/send! app "/environments/env-1/preview" (assoc preview :lifetimeMinutes 5 :maxMinutes limit)))) limit))
    (is (empty? (browser/changes store)))))

(deftest ^{:stratum 0} cancel-names-the-revision-shown
  (let [[store app] (browser/opened samples/environment)
        started (browser/send! app "/environments/env-1/reset" (browser/hidden-fields (browser/visit app "/environments/env-1/reset")))
        uri (get-in started [:headers "Location"])]
    (is (= 303 (:status (browser/send! app (str uri "/cancel") (browser/hidden-fields (browser/visit app uri))))))
    (is (= {:operationRevision 1} (get-in (last (browser/changes store)) [:body :arguments])))))

(deftest ^{:stratum 0} only-cancellable-work-can-be-cancelled
  (let [[store app] (browser/opened samples/environment)
        started (browser/send! app "/environments/env-1/reset" (browser/hidden-fields (browser/visit app "/environments/env-1/reset")))
        uri (get-in started [:headers "Location"])
        fields (browser/hidden-fields (browser/visit app uri))
        _ (is (browser/shows? (browser/visit app uri) "/cancel\""))
        cancellation (get-in (browser/send! app (str uri "/cancel") fields) [:headers "Location"])]
    (is (not (browser/shows? (browser/visit app cancellation) "/cancel\"")) "a cancellation cannot be cancelled")
    (is (= 409 (:status (browser/send! app (str cancellation "/cancel") (assoc fields :key "other-1")))))
    (swap! store update-in [:operations (subs uri 12)] assoc :state "applied" :cancellable false)
    (is (not (browser/shows? (browser/visit app uri) "/cancel\"")))
    (is (= 409 (:status (browser/send! app (str uri "/cancel") (assoc fields :key "other-2")))))
    (is (= 404 (:status (browser/send! app "/operations/00000000-0000-4000-8000-000000000999/cancel" (assoc fields :key "other-3")))))))

(deftest ^{:stratum 0} clone-offers-the-projects-the-service-allows
  (let [[store app] (browser/opened samples/environment)
        page (browser/visit app "/environments/env-1/clone")
        reset (browser/hidden-fields (browser/visit app "/environments/env-1/reset"))
        _ (swap! store update :projects conj "p-empty")
        cloned (browser/send! app "/environments/env-1/clone" (assoc (browser/hidden-fields page) :destinationProject "p-empty"))]
    (is (= 303 (:status (browser/send! app "/environments/env-1/reset" reset))) "a clone does not outdate a reviewed reset")
    (is (browser/shows? page "No definitions yet") "a project needs no definitions to be a destination")
    (let [operation (browser/visit app (get-in cloned [:headers "Location"]))]
      (is (= [303 200] (map :status [cloned operation])))
      (is (not (browser/shows? operation "/environments/env-1")) "the source is not the clone"))
    (doseq [without [#(assoc % :cloneDestinations []) #(dissoc % :cloneDestinations)]]
      (swap! store update-in [:environments "env-1"] without)
      (let [page (browser/visit app "/environments/env-1/clone")]
        (is (browser/shows? page "no project you may clone"))
        (is (not (browser/shows? page "<form")))))))

(deftest ^{:stratum 0} a-refused-change-links-the-operation-it-recorded
  (let [recorded "00000000-0000-4000-8000-000000000009"
        [store app] (browser/opened samples/environment)
        reset (browser/hidden-fields (browser/visit app "/environments/env-1/reset"))
        uri (get-in (browser/send! app "/environments/env-1/reset" reset) [:headers "Location"])
        cancel (browser/hidden-fields (browser/visit app uri))]
    (swap! store assoc :refuse (rules/answer 422 {:operationId recorded}))
    (doseq [[to form] [["/environments/env-1/reset" (assoc reset :key "again-1")] [(str uri "/cancel") cancel]]]
      (is (browser/shows? (browser/send! app to form) (str "href=\"/operations/" recorded "\"")) to))))

(deftest ^{:stratum 0} a-target-the-environment-does-not-list-is-refused
  (let [[store app] (browser/opened samples/environment)
        uri "/environments/env-1/"
        clone (browser/hidden-fields (browser/visit app (str uri "clone")))
        withdraw (browser/hidden-fields (browser/visit app (str uri "revoke-preview?preview=pv-1")))]
    (doseq [[stale key] [[{} "fresh"] [{:expectedRevision 6} "stale"]]]
      (is (= 404 (:status (browser/send! app (str uri "clone") (merge clone stale {:key (str key "-1") :destinationProject "p-hidden"})))) key)
      (is (= 404 (:status (browser/send! app (str uri "revoke-preview") (merge withdraw stale {:key (str key "-2") :previewId "pv-other"})))) key))
    (is (empty? (:operations @store)))))

(deftest ^{:stratum 0} an-operation-outside-the-callers-projects-looks-missing
  (let [[store app] (browser/opened samples/environment)
        clone (assoc (browser/hidden-fields (browser/visit app "/environments/env-1/clone")) :destinationProject "p-apollo")
        reset (browser/hidden-fields (browser/visit app "/environments/env-1/reset"))
        started (fn [uri form] (get-in (browser/send! app uri form) [:headers "Location"]))
        [cloned changed :as uris] [(started "/environments/env-1/clone" clone) (started "/environments/env-1/reset" reset)]
        cancels (mapv #(browser/hidden-fields (browser/visit app %)) uris)
        cancelled (started (str changed "/cancel") (peek cancels))]
    (swap! store #(-> % (assoc :projects #{}) (update :environments dissoc "env-1")))
    (doseq [uri [cloned changed cancelled]]
      (is (= 404 (:status (browser/visit app uri))) uri))
    (doseq [[uri fields] (map vector uris cancels) [revision key] [[1 "current"] [9 "stale"]]]
      (is (= 404 (:status (browser/send! app (str uri "/cancel") (assoc fields :key (str key (last uri)) :operationRevision revision)))) key))
    (is (= 404 (:status (browser/send! app "/environments/env-1/clone" clone))) "nor does repeating the request reveal it")
    (is (= 3 (count (:operations @store))))))

(deftest ^{:stratum 0} an-expired-preview-is-not-counted-as-active
  (doseq [[expires-at shown] [["2026-01-15T12:30:00Z" "<dd>1</dd>"] [samples/now "<dd>0</dd>"]] verb ["reset" "destroy"]
          :let [[_ app] (browser/opened (update-in samples/environment [:previews 0] assoc :expiresAt expires-at))]]
    (is (browser/shows? (browser/visit app (str "/environments/env-1/" verb)) shown) (str verb " " expires-at))))

(deftest ^{:stratum 0} a-preview-is-recovered-after-its-limit-changed
  (let [store (rules/store samples/environment)
        limited #(portal/handler {:origin browser/origin :settings {:preview/default-minutes 10 :preview/max-minutes %}
                                  :authenticate (constantly {:csrf-token "token-1" :request! (service/port store)})})
        [before after] (map limited [60 30])
        uri "/environments/env-1/preview"
        fields (assoc (browser/hidden-fields (browser/visit before uri)) :lifetimeMinutes 60)]
    (swap! store assoc :lost-reply true)
    (let [lost (browser/send! before uri fields)]
      (swap! store dissoc :lost-reply)
      (is (= 303 (:status (browser/send! after uri (browser/hidden-fields lost)))))
      (is (= 1 (count (:operations @store)))))
    (is (= 400 (:status (browser/send! after uri (assoc (browser/hidden-fields (browser/visit after uri)) :lifetimeMinutes 60)))) "a new request keeps the new limit")))

(deftest ^{:stratum 0} a-change-is-only-sent-for-the-account-it-was-made-from
  (let [[store app] (browser/opened samples/environment)
        form (fn [uri extra] (merge (browser/hidden-fields (browser/visit app uri)) extra))
        started (get-in (browser/send! app "/environments/env-1/reset" (form "/environments/env-1/reset" {})) [:headers "Location"])
        forms (into [[(str started "/cancel") (form started {})]]
                    (for [[verb extra] {"reset" {} "clone" {:destinationProject "p-apollo"} "preview" {:lifetimeMinutes 30} "destroy" {:confirmName "checkout-fix"}}
                          :let [uri (str "/environments/env-1/" verb)]]
                      [uri (form uri extra)]))
        sent (count (browser/changes store))]
    (swap! store assoc-in [:capabilities :operator :id] "u-bob")
    (doseq [[uri fields] forms]
      (let [page (browser/send! app uri fields)]
        (is (= 403 (:status page)) uri)
        (is (browser/shows? page "belongs to another account") uri)))
    (is (= sent (count (browser/changes store))))))

(deftest ^{:stratum 0} a-wrong-answer-does-not-bring-back-a-withdrawn-action
  (let [[store app] (browser/opened samples/environment)
        forms (into {} (for [[verb extra] {"destroy" {:confirmName "wrong"} "preview" {:lifetimeMinutes 0}}
                             :let [uri (str "/environments/env-1/" verb)]]
                         [uri (merge (browser/hidden-fields (browser/visit app uri)) extra)]))]
    (swap! store assoc-in [:environments "env-1" :actions] ["reset"])
    (doseq [[uri fields] forms
            :let [page (browser/send! app uri fields)]]
      (is (= 403 (:status page)) uri)
      (is (not (browser/shows? page "<form")) uri))
    (is (empty? (browser/changes store)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} evidence-is-shown-and-never-assumed
  (doseq [[checks texts] [[(:checks samples/environment) ["<code>ev-1</code>" "data-tone=\"ok\">Passed<" "Probe not installed" "Not run"]]
                          [[{:scope "data" :check "schema" :status "pass"} {:scope "network" :check "schema" :status "fail" :evidenceRef "report 7#2"}]
                           ["data-words=\"data, schema, Passed without evidence\"" "data-words=\"network, schema, Failed\""
                            "data-tone=\"warn\">Passed without evidence<" "No reason given" "data · schema" "data-tone=\"bad\">Failed<" "<code>report 7#2</code>"]]
                          [[] ["No checks have been reported."]]]
          :let [[_ app] (browser/opened (env-with :checks checks :verification "unrun"))
                page (browser/visit app "/environments/env-1")]
          text texts]
    (is (browser/shows? page text) text)
    (is (apply distinct? (map second (re-seq #"data-status=\"([^\"]*)\"" (:body page)))) "each row is announced by itself")))

(deftest ^{:stratum 1} actions-the-service-does-not-list-are-refused
  (let [[_ app] (browser/opened (env-with :actions ["clone"]))]
    (is (not (browser/shows? (browser/visit app "/environments/env-1") "Reset data")))
    (is (= 403 (:status (browser/visit app "/environments/env-1/reset"))))))

(deftest ^{:stratum 1} a-check-with-blank-evidence-is-refused
  (doseq [blank ["" " " "\u00a0"]
          :let [[_ app] (browser/opened (env-with :checks [{:scope "data" :check "schema" :status "pass" :evidenceRef blank}]))]]
    (is (= 502 (:status (browser/visit app "/environments/env-1"))) (pr-str blank))))
