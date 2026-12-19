;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-admission.interface-test
  (:require
   [ai.miniforge.registry-admission.interface :as sut]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.time Instant]
   [java.util Base64]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} now (Instant/parse "2026-12-14T08:00:00Z"))

(def ^{:private true :stratum 0} host "registry.test:5000")

(defn- ^{:stratum 0} header [username secret]
  (str "Basic " (.encodeToString (Base64/getEncoder) (.getBytes (str username ":" secret) "UTF-8"))))

(defn- ^{:stratum 0} scope
  "A scope of a new run that ends `seconds` after `at`."
  [at seconds]
  {:scope/tenant-id (random-uuid)
   :scope/run-id (random-uuid)
   :scope/expires-at (.plusSeconds ^Instant at seconds)})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} path [{:credential/keys [prefix]}]
  (str "/v2/" (subs prefix (inc (count host))) "app/manifests/latest"))

(defn- ^{:stratum 1} outcome
  "The target a request goes to, or the status it is answered with."
  [issued {:credential/keys [username secret]} path at & [request]]
  (let [{:admission/keys [target answer]} (sut/admit issued (merge {:request/method "GET" :request/path path
                                                                    :request/authorization (header username secret)}
                                                                   request)
                                                     at)]
    (or target (:answer/status answer))))

(defn- ^{:stratum 1} issue!
  "A credential of a new run, good for a minute."
  [issued]
  (sut/issue! issued host (scope now 60) now))

(deftest ^{:stratum 1} refusals-are-registry-errors-test
  (testing "given no credential → the challenge and the error a registry client reads"
    (let [{:answer/keys [status headers body]}
          (:admission/answer (sut/admit (atom {}) {:request/method "GET" :request/path "/v2/"} now))]
      (is (= [401 "Basic realm=\"miniforge\""] [status (get headers "WWW-Authenticate")]))
      (is (= "UNAUTHORIZED" (get-in (json/parse-string body true) [:errors 0 :code]))))))

(deftest ^{:stratum 1} invalid-scopes-get-no-credential-test
  (testing "given a scope that names no run, or ends now → an anomaly, and nothing is issued"
    (let [issued (atom {})]
      (doseq [invalid [(dissoc (scope now 60) :scope/run-id) (scope now 0)]]
        (is (= :invalid-input (:anomaly/type (sut/issue! issued host invalid now)))))
      (is (empty? @issued)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} secrets-are-not-kept-test
  (testing "given an issued credential → the store does not hold its secret"
    (let [issued (atom {})
          {:credential/keys [secret]} (issue! issued)]
      (is (not (str/includes? (pr-str @issued) secret))))))

(deftest ^{:stratum 2} expired-credentials-are-dropped-test
  (testing "given a credential issued after another expired → only the new one is kept"
    (let [issued (atom {})]
      (issue! issued)
      (let [later (.plusSeconds now 60)
            {:credential/keys [id]} (sut/issue! issued host (scope later 60) later)]
        (is (= [id] (keys @issued)))))))

(deftest ^{:stratum 2} credentials-cover-their-run-test
  (let [issued (atom {})
        [own other] (repeatedly 2 #(issue! issued))]
    (testing "given a credential that works → its own repositories, and the version check"
      (is (= (path own) (outcome issued own (path own) now)))
      (is (= 200 (outcome issued own "/v2/" now))))
    (testing "given another run's repository → denied"
      (is (= 403 (outcome issued own (path other) now))))
    (testing "given another run of its tenant, or a name that begins like its own → denied"
      (let [[_ tenant run] (re-find #"^/v2/([^/]+)/([^/]+)/" (path own))]
        (doseq [repository [(str tenant "/" (random-uuid) "/app") (str tenant "/" run "0/app") (str tenant "/" run)]]
          (is (= 403 (outcome issued own (str "/v2/" repository "/manifests/latest") now))))))
    (testing "given a blob mounted from another run's repository → denied"
      (let [uploads (str/replace (path own) "manifests/latest" "blobs/uploads/")
            from (second (re-find #"^/v2/(.*)/manifests" (path other)))]
        (is (= 403 (outcome issued own uploads now {:request/method "POST"
                                                    :request/query (str "mount=sha256:ab&from=" from)})))))
    (testing "given a request no push or pull makes → unsupported"
      (is (= 405 (outcome issued own "/v2/_catalog" now))))))

(deftest ^{:stratum 2} other-credentials-are-unauthorized-test
  (let [issued (atom {})
        [own other] (repeatedly 2 #(issue! issued))
        refused? (fn [credential at] (= 401 (outcome issued credential (path own) at)))]
    (testing "given a wrong secret, another's secret or an unknown name → unauthorized"
      (is (refused? (assoc own :credential/secret "wrong") now))
      (is (refused? (update own :credential/secret str ":more") now))
      (is (refused? (assoc own :credential/secret (:credential/secret other)) now))
      (is (refused? (assoc own :credential/username "unknown") now)))
    (testing "given the moment it expires → unauthorized, and not before"
      (is (not (refused? own (.plusSeconds now 59))))
      (is (refused? own (.plusSeconds now 60))))
    (testing "given a revocation → unauthorized, and the other still works"
      (sut/revoke! issued (:credential/id own))
      (is (refused? own now))
      (is (= (path other) (outcome issued other (path other) now))))
    (testing "given a header that is not a username and a password → unauthorized"
      (doseq [authorization ["Basic" "Basic !!" "Basic YQ==" "Bearer abc" ""]]
        (is (= 401 (get-in (sut/admit issued {:request/method "GET" :request/path "/v2/"
                                              :request/authorization authorization} now)
                           [:admission/answer :answer/status])))))))
