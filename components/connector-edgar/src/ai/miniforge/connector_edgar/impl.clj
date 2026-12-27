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
(ns ai.miniforge.connector-edgar.impl
  "Implementation functions for the EDGAR connector.
   Queries SEC EDGAR EFTS for filings, fetches filing documents,
   and extracts structured data from XML."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.connector.interface :as connector]
            [ai.miniforge.connector-edgar.messages :as msg]
            [ai.miniforge.connector-http.interface :as http]
            [ai.miniforge.response.interface :as response]
            [babashka.http-client :as bb-http]
            [cheshire.core :as cheshire]
            [clojure.data.xml :as xml]
            [clojure.string :as str])
  (:import [java.io ByteArrayInputStream]
           [java.time LocalDate]
           [java.time.format DateTimeFormatter]
           [java.time.temporal TemporalAdjusters]
           [java.util UUID]))

;------------------------------------------------------------------------------ Layer 0

;; -- Handle state --
(def ^{:stratum 0} ^:private handles (connector/create-handle-registry))

;; -- Rate limiting --
(def ^{:stratum 0} ^:private last-request-at (atom 0))

;; -- XML parsing --
(defn- ^{:stratum 0} parse-xml
  "Parse a byte-array as XML, return the root element. `clojure.data.xml`
   elements are records shaped `{:tag :attrs :content}` with content
   being a seq of child elements and text strings."
  [^bytes xml-bytes]
  (xml/parse (ByteArrayInputStream. xml-bytes)))

(defn- ^{:stratum 0} elements-by-tag
  "Return every descendant element whose `:tag` matches `tag-kw`.
   Depth-first, excluding `el` itself — matches the javax.xml
   `getElementsByTagName` it replaces. `(rest (tree-seq …))` drops the
   root; `tree-seq` is otherwise self-inclusive."
  [el tag-kw]
  (filter (fn [n] (and (map? n) (= tag-kw (:tag n))))
          (rest (tree-seq :content :content el))))

;; -- Aggregation --
(defn- ^{:stratum 0} monthly-windows
  "Generate [start end] date string pairs for each month from start to today."
  [^String start-date-str]
  (let [start  (LocalDate/parse start-date-str)
        today  (LocalDate/now)
        fmt    DateTimeFormatter/ISO_LOCAL_DATE]
    (loop [d (.withDayOfMonth start 1)
           windows []]
      (if (.isAfter d (.withDayOfMonth today 1))
        windows
        (let [month-end (.with d (TemporalAdjusters/lastDayOfMonth))
              end       (if (.isAfter month-end today) today month-end)]
          (recur (.plusMonths d 1)
                 (conj windows [(.format d fmt) (.format end fmt)])))))))

(defn- ^{:stratum 0} count-by-code
  "Count transactions matching a given code."
  [txns code]
  (count (filter #(= code (:code %)) txns)))

(defn- ^{:stratum 0} handle-anomaly->response
  "Convert connector handle validation anomalies to the response anomaly shape
   expected by current connector protocol consumers."
  [handle-anomaly]
  (response/make-anomaly :anomalies/not-found
                         (:anomaly/message handle-anomaly)
                         (:anomaly/data handle-anomaly)))

(defn ^{:stratum 0} do-checkpoint [cursor-state]
  (connector/checkpoint-result cursor-state))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} get-handle [handle] (connector/get-handle handles handle))

(defn ^{:stratum 1} store-handle! [handle state] (connector/store-handle! handles handle state))

(defn ^{:stratum 1} remove-handle! [handle] (connector/remove-handle! handles handle))

(defn- ^{:stratum 1} rate-limit!
  "Sleep to enforce requests-per-second. Callers are serialized on the
   shared timestamp: without the lock, concurrent callers read the same
   last-request time, all skip the wait, and exceed the SEC's rate limit."
  [rps]
  (locking last-request-at
    (reset! last-request-at (http/time-based-acquire! rps @last-request-at))))

(defn- ^{:stratum 1} text-content
  "Concatenated text content of the first descendant element with
   `tag-kw`, or nil when empty. Matches the javax.xml
   `getTextContent` behaviour the caller expects."
  [el tag-kw]
  (when-let [match (first (elements-by-tag el tag-kw))]
    (let [text (->> (tree-seq :content :content match)
                    (filter string?)
                    (apply str))]
      (when-not (empty? text) text))))

;; -- Source --
(defn- ^{:stratum 1} require-handle
  "Retrieve handle state or return an anomaly."
  [handle]
  (connector/require-handle handles handle
                            {:message (msg/t :edgar/handle-not-found {:handle handle})}))

;------------------------------------------------------------------------------ Layer 2

;; -- HTTP helpers --
(defn- ^{:stratum 2} fetch-url
  "Fetch a URL with the SEC-required User-Agent header."
  [url user-agent]
  (rate-limit! 8)
  (let [resp (bb-http/get url {:headers {"User-Agent" user-agent}
                               :as      :bytes
                               :throw   false
                               :timeout 30000})
        status (:status resp)]
    (when (<= 200 status 299)
      (:body resp))))

;; -- Form 4 transaction extraction --
(defn- ^{:stratum 2} extract-form4-transactions
  "Extract open-market P/S transactions from Form 4 XML bytes."
  [^bytes xml-bytes transaction-codes]
  (try
    (let [root (parse-xml xml-bytes)]
      (for [txn (elements-by-tag root :nonDerivativeTransaction)
            :let [code   (text-content txn :transactionCode)
                  shares (text-content txn :transactionShares)
                  price  (text-content txn :transactionPricePerShare)]
            :when (and code (contains? transaction-codes code))]
        {:code   code
         :shares (when shares (parse-double shares))
         :price  (when price (parse-double price))}))
    (catch Exception _ [])))

;; -- Lifecycle --
(defn ^{:stratum 2} do-connect
  "Validate config, register handle."
  [config _auth]
  (let [form-type  (:edgar/form-type config)
        user-agent (:edgar/user-agent config)
        aggregation (:edgar/aggregation config)]
    (cond
      (nil? form-type)   (response/throw-anomaly! :anomalies/incorrect
                                                  (msg/t :edgar/form-type-required)
                                                  {:config config})
      (nil? user-agent)  (response/throw-anomaly! :anomalies/incorrect
                                                  (msg/t :edgar/user-agent-required)
                                                  {:config config})
      (nil? aggregation) (response/throw-anomaly! :anomalies/incorrect
                                                  (msg/t :edgar/aggregation-required)
                                                  {:config config})
      :else
      (let [handle (str (UUID/randomUUID))]
        (store-handle! handle {:config config})
        (connector/connect-result handle)))))

(defn ^{:stratum 2} do-close [handle]
  (remove-handle! handle)
  (connector/close-result))

(defn ^{:stratum 2} do-discover [handle]
  (let [handle-state (require-handle handle)]
    (if (anomaly/anomaly? handle-state)
      (handle-anomaly->response handle-state)
      (let [{:keys [config]} handle-state]
        (connector/discover-result [{:schema/name        (:edgar/form-type config)
                                     :schema/aggregation (:edgar/aggregation config)}])))))

;------------------------------------------------------------------------------ Layer 3

(defn- ^{:stratum 3} fetch-json
  "Fetch a URL and parse response as JSON."
  [url user-agent]
  (when-let [body (fetch-url url user-agent)]
    (cheshire/parse-string (String. ^bytes body "UTF-8") keyword)))

(defn- ^{:stratum 3} fetch-filing-xml
  "Fetch a filing's XML document. Tries common filenames."
  [archives-base adsh cik user-agent filenames]
  (let [adsh-path (str/replace adsh "-" "")
        cik-num   (str (parse-long cik))]
    (some (fn [fname]
            (fetch-url (str archives-base "/" cik-num "/" adsh-path "/" fname)
                       user-agent))
          filenames)))

;------------------------------------------------------------------------------ Layer 4

;; -- EDGAR EFTS API --
(defn- ^{:stratum 4} search-filings
  "Search EDGAR EFTS for filings of a given form type in a date range."
  [efts-base form-type start-date end-date sample-size user-agent]
  (let [url (str efts-base
                 "?q=%22" form-type "%22"
                 "&forms=" form-type
                 "&dateRange=custom"
                 "&startdt=" start-date
                 "&enddt=" end-date
                 "&_source=adsh,ciks,file_date"
                 "&from=0&size=" sample-size)]
    (when-let [data (fetch-json url user-agent)]
      (get-in data [:hits :hits]))))

(defn- ^{:stratum 4} fetch-filing-transactions
  "Fetch and extract transactions from a single EFTS hit."
  [archives-base hit user-agent filenames transaction-codes]
  (let [src  (:_source hit)
        adsh (:adsh src)
        cik  (first (:ciks src))]
    (when (and adsh cik)
      (when-let [xml (fetch-filing-xml archives-base adsh cik user-agent filenames)]
        (extract-form4-transactions xml transaction-codes)))))

;------------------------------------------------------------------------------ Layer 5

(defn- ^{:stratum 5} aggregate-buy-sell-ratio
  "Aggregate Form 4 transactions into monthly buy:sell ratio records."
  [config user-agent]
  (let [{:edgar/keys [start-date sample-size transaction-codes
                      series-id filing-filenames]} config
        efts-base     (get config :edgar/efts-base-url "https://efts.sec.gov/LATEST/search-index")
        archives-base (get config :edgar/archives-base-url "https://www.sec.gov/Archives/edgar/data")
        codes   (or transaction-codes #{"P" "S"})
        fnames  (or filing-filenames ["form4.xml" "ownership.xml" "primary_doc.xml"])
        windows (monthly-windows (or start-date "2025-01-01"))]
    (vec
     (for [[start end] windows
           :let [hits    (or (search-filings efts-base "4" start end
                                             (or sample-size 200)
                                             user-agent)
                             [])
                 sample  (take (or sample-size 200) hits)
                 txns    (mapcat #(fetch-filing-transactions archives-base % user-agent fnames codes) sample)
                 buys    (count-by-code txns "P")
                 sells   (count-by-code txns "S")
                 ratio   (if (pos? sells)
                           (double (/ buys sells))
                           0.0)]]
       {:date      start
        :series_id (or series-id "INSIDER_BUY_SELL_RATIO")
        :value     (format "%.4f" ratio)}))))

;------------------------------------------------------------------------------ Layer 6

(defn ^{:stratum 6} do-extract
  "Extract aggregated records from EDGAR filings."
  [handle _opts]
  (let [handle-state (require-handle handle)]
    (if (anomaly/anomaly? handle-state)
      (handle-anomaly->response handle-state)
      (let [{:keys [config]} handle-state
            user-agent (:edgar/user-agent config)
            records    (case (:edgar/aggregation config)
                         :monthly-buy-sell-ratio
                         (aggregate-buy-sell-ratio config user-agent)

                         (response/throw-anomaly! :anomalies/unsupported
                                                  (msg/t :edgar/aggregation-unknown {:agg (:edgar/aggregation config)})
                                                  {:aggregation (:edgar/aggregation config)}))]
        (connector/extract-result records nil false)))))
