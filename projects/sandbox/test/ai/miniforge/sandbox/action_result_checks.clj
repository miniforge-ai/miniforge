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
(ns ai.miniforge.sandbox.action-result-checks
  (:require
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-client.interface.installation :as installation]
   [ai.miniforge.sandbox-client.interface.socket :as socket]
   [ai.miniforge.sandbox-client.interface.operations :as client]
   [ai.miniforge.sandbox-http.action-publication :as publication]
   [ai.miniforge.sandbox-http.data-actions :as data]
   [ai.miniforge.sandbox-lifecycle.interface.action-record :as action]
   [cheshire.core :as json]
   [clojure.test :refer [is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} substitute! [{:keys [send!] :as settings} op path value]
  (let [changed (atom false)
        replace! (fn [request]
                   (let [{:keys [body] :as response} (send! request)]
                     (if (= (str "/v1/operations/" op "/events") (:target request))
                       (let [page (json/parse-string (String. ^bytes body "UTF-8"))
                             altered (if (= :source path)
                                       (update page "events" (fn [rows] (mapv #(assoc % "sourceEnvironmentId" value) rows)))
                                       (assoc-in page path value))
                             wire (json/generate-string altered)]
                         (reset! changed true)
                         (assoc response :body (.getBytes ^String wire "UTF-8")))
                       response)))
        result (client/invoke! (assoc settings :send! replace!) [:status op])]
    (is @changed)
    (when (= ["nextCursor"] path)
      (is (= {:outcome :uncertain :operation-id op} result)))
    (is (contains? #{:resync :uncertain} (:outcome result)))))

(defn- ^{:stratum 0} installed! [{:keys [enrollment path send! pins] :as settings} receipt op]
  (let [credential (.toRealPath path (make-array java.nio.file.LinkOption 0))
        local (assoc settings :path credential :owner enrollment)
        status! #(installation/invoke! local [:status op])
        publish! #(installation/record-result! local %)]
    (with-redefs [socket/exchange! (fn [_ _ _ req] (send! req))]
      (is (= :uncertain (:outcome (status!))))
      (doseq [bad [(assoc receipt :status :failed) (assoc receipt :verifier nil)
                   (assoc receipt :action :sandbox/create) (assoc receipt :source "../x")
                   (assoc receipt :digest "bad") (assoc receipt :mapping-revision 0)
                   (assoc-in receipt [:pins :tenant] (str (random-uuid))) (assoc receipt :extra "x")]]
        (is (nil? (publish! bad))))
      (is (true? (publish! receipt)))
      (is (true? (publish! receipt)))
      (is (nil? (publish! (assoc receipt :evidence (random-uuid)))))
      (is (= :verified (:outcome (status!))))
      (let [changed (assoc local :pins (assoc pins :target "wrong"))]
        (is (not= :verified (:outcome (installation/invoke! changed [:status op]))))))))

(defn- ^{:stratum 0} preserve! [ports journal row item observation]
  (let [op (:operation-id item)
        check! (fn [_ seen proof] (if (and (= item seen) (= observation proof)) :allow :deny))
        configured (assoc ports :confirm-result! check!)
        reopened (dissoc configured :observe-result!)
        retain! #(action/retain-result! % journal row op)
        read! (partial action/retained-result! reopened journal)]
    (is (nil? (read! item)))
    (is (not= (:source observation) (str (get-in item [:lease :lease/task-id]))))
    (let [wrong (assoc observation :source (str (get-in item [:lease :lease/task-id])))]
      (is (nil? (retain! (assoc configured :observe-result! (constantly wrong) :confirm-result! (constantly :allow))))))
    (is (nil? (retain! (assoc configured :approve! (constantly :deny)))))
    (is (nil? (retain! (assoc configured :confirm-result! (constantly :deny)))))
    (is (nil? (read! item)))
    (is (= observation (retain! configured)))
    (is (= observation (retain! configured)))
    (is (= observation (read! item)))
    (doseq [bad [(assoc reopened :read! (constantly :deny))
                 (assoc reopened :confirm-result! (constantly :deny))
                 (dissoc reopened :confirm-result!)
                 (assoc-in reopened [:actor :session] (random-uuid))]]
      (is (nil? (action/retained-result! bad journal item))))
    (is (nil? (read! (assoc item :digest "altered"))))
    (is (nil? (action/retained-result! reopened (assoc journal :expected (:expected reopened)) item)))
    (let [verify? signing/signed?
          refuse? (fn [key message signature]
                    (and (not= :sandbox/action-observation-v1 (get-in message [2 0]))
                         (verify? key message signature)))]
      (with-redefs [signing/signed? refuse?]
        (is (nil? (read! item)))))
    (let [fence (:fence reopened)
          lose! (fn [_ _ _] (.unlock fence) :allow)
          visible? (atom true)
          withdraw! (fn [_ _ _] (reset! visible? false) :allow)
          hidden (assoc reopened :read! (fn [_ _] (if @visible? :allow :deny)) :confirm-result! withdraw!)]
      (is (nil? (action/retained-result! hidden journal item)))
      (is (false? @visible?))
      (try
        (is (nil? (action/retained-result! (assoc reopened :confirm-result! lose!) journal item)))
        (is (not (.isHeldByCurrentThread fence)))
        (finally (when-not (.isHeldByCurrentThread fence) (.lock fence)))))
    (is (nil? (retain! (assoc configured :observe-result! (constantly (assoc observation :evidence (random-uuid)))
                              :confirm-result! (constantly :allow)))))
    (is (= observation (read! item)))
    (assoc reopened :observe-result! read!)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} finish! [service live reply call! settings]
  (let [op (parse-uuid (get-in reply [:value "operationId"]))
        row (first (:rows @live))
        journal (:journal service)
        actor (assoc (:context @live) :clock (:clock service) :confirm! (:confirm! @live))
        config (data/ports service actor (:actions @live) identity)
        item (action/claim! config journal row op)
        copy? (= :sandbox/clone (:action item))
        fresh (assoc (:lease row) :lease/task-id (random-uuid) :lease/run-id (random-uuid)
                     :lease/environment-uid "clone")
        lease (if copy? fresh (:lease row))
        observation {:operation op :attempt (:correlation item) :source (str (get-in row [:object :id]))
                     :lease lease :target (str (if copy? (:lease/task-id lease) (get-in row [:object :id])))
                     :project (when copy? "copy")
                     :digest (:digest item) :evidence (random-uuid) :verifier (random-uuid) :status :passed}
        ports (preserve! (assoc config :observe-result! (constantly observation)) journal row item observation)
        receipt (assoc (select-keys observation [:operation :attempt :source :target :digest :evidence :verifier :status])
                       :action (:action item) :request (:task-id item) :pins (:pins settings)
                       :mapping-revision (:mapping-revision item) :revision (:revision item))
        lookup! (fn [pins id]
                  (when (= (:pins settings) pins)
                    (some-> (action/receipt! ports journal id) (assoc :pins pins))))
        trusted (assoc settings :action-receipt! lookup!)]
    (is (= op (:operation-id item)))
    (doseq [[step pos] [[:begin 3] [:observe 4] [:finish 5]]]
      (is (nil? (lookup! (:pins settings) op)))
      (is (= pos (action/complete! ports journal row op step))))
    (is (= receipt (lookup! (:pins settings) op)))
    (let [prior @live
          output (atom [])
          report! (fn [_ _ _ _ value] (swap! output conj value) true)
          status! #(call! [:status op])]
      (try
        (with-redefs [publication/publish! report!]
          (swap! live update :actions assoc :observe-result! (:observe-result! ports) :disclose! (constantly :deny))
          (status!)
          (is (empty? @output))
          (swap! live assoc-in [:actions :disclose!] (constantly :allow))
          (status!)
          (is (= [(dissoc receipt :pins)] @output))
          (reset! output [])
          (swap! live assoc-in [:actions :read!] (constantly :deny))
          (is (= :missing (:outcome (status!))))
          (is (empty? @output)))
        (finally (reset! live prior))))
    (installed! settings (lookup! (:pins settings) op) op)
    (is (nil? (lookup! (:pins settings) (random-uuid))))
    (is (nil? (action/receipt! (assoc ports :read! (constantly :deny)) journal op)))
    (is (nil? (action/receipt! (assoc-in ports [:actor :session] (random-uuid)) journal op)))
    (is (= (dissoc receipt :pins) (action/receipt! (assoc ports :approve! (constantly :deny)) journal op)))
    (let [fence (:fence ports)
          release! (fn [_] (.unlock fence) observation)
          reads (atom 0)
          withdraw! (fn [_ _] (if (= 1 (swap! reads inc)) :allow :deny))]
      (is (nil? (action/receipt! (assoc ports :read! withdraw!) journal op)))
      (is (= 2 @reads))
      (try
        (is (nil? (action/receipt! (assoc ports :observe-result! release!) journal op)))
        (is (not (.isHeldByCurrentThread fence)))
        (finally (when-not (.isHeldByCurrentThread fence) (.lock fence)))))
    (doseq [wrong [(assoc observation :attempt (random-uuid)) (assoc observation :operation (random-uuid))
                   (assoc observation :status :failed) (assoc observation :evidence (random-uuid))
                   (assoc observation :verifier (random-uuid)) (assoc observation :source (str (random-uuid)))]]
      (is (nil? (action/receipt! (assoc ports :observe-result! (constantly wrong)) journal op))))
    (let [send! (:send! settings)
          unavailable! (fn [req] (if (.contains ^String (:target req) "/events") {:status 404 :body (byte-array 0)} (send! req)))
          pending (call! [:status op])]
      (is (= :uncertain (:outcome pending)))
      (is (= 5 (:position pending)))
      (is (string? (:cursor pending)))
      (is (= pending (client/invoke! (assoc settings :send! unavailable!) [:status op]))))
    (let [offline! (fn [_ _] (throw (java.io.IOException. "offline")))
          result (client/invoke! (assoc settings :action-receipt! offline!) [:status op])]
      (is (= (call! [:status op]) result)))
    (let [interrupt! (fn [_ _] (.interrupt (Thread/currentThread)) receipt)
          result (client/invoke! (assoc settings :action-receipt! interrupt!) [:status op])
          interrupted? (Thread/interrupted)]
      (is interrupted?)
      (is (= :interrupted (:outcome result))))
    (doseq [wrong [(dissoc receipt :evidence) (update receipt :revision inc) (update receipt :mapping-revision inc)
                   (assoc receipt :operation (random-uuid)) (assoc-in receipt [:pins :target] "other")
                   (assoc receipt :source (str (random-uuid))) (assoc receipt :status :failed)
                   (assoc receipt :attempt (random-uuid)) (assoc receipt :evidence (random-uuid))]]
      (let [changed (assoc settings :action-receipt! (constantly wrong))]
        (is (= (call! [:status op]) (client/invoke! changed [:status op])))))
    (let [result (client/invoke! trusted [:status op])]
      (is (= :verified (:outcome result)))
      (is (= (:target observation) (get-in result [:value "environmentId"]))))
    (when copy? (substitute! trusted op :source (str (random-uuid))))
    (doseq [[path value] [[["events" 0 "payload" "policyRevision"] "policy-937-relations-459"]
                          [["events" 0 "payload" "intentDigest"] (apply str (repeat 64 "a"))]
                          [["events" 0 "payload" "requestRef"] (str (random-uuid))]
                          [["events" 3 "payload" "verifierRef"] (str (random-uuid))]
                          [["events" 3 "payload" "evidenceRef"] (str (random-uuid))]
                          [["events" 3 "payload" "status"] "failed"]
                          [["events" 3 "payload" "checkId"] "foreign"]
                          [["events" 4 "payload" "attemptRef"] (str (random-uuid))]
                          [["events" 1 "payload" "decision"] "deny"]
                          [["events" 0 "payload" "action"] "create"]
                          [["events" 3 "environmentId"] (str (random-uuid))]
                          [["events" 0 "sourceEnvironmentId"] (str (random-uuid))]
                          [["nextCursor"] "other"]]]
      (substitute! trusted op path value))))
