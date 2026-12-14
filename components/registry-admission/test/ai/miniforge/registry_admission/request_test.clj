;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-admission.request-test
  (:require
   [ai.miniforge.registry-admission.request :as sut]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} digest (str "sha256:" (str/join (repeat 64 "a"))))

(defn- ^{:stratum 0} asked
  "The target and the repositories of a request under `/v2/`, or nil."
  [method path & [query]]
  (when-let [{:request/keys [target repositories]} (sut/parse method (str "/v2/" path) query)]
    [(subs target (count "/v2/")) repositories]))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} push-and-pull-requests-are-read-test
  (testing "given each request a push or a pull makes → its repository, and the same target"
    (doseq [[method resource query] [["HEAD" (str "blobs/" digest)]
                                     ["GET" (str "blobs/" digest)]
                                     ["POST" "blobs/uploads/"]
                                     ["PATCH" "blobs/uploads/0b5c-1" "_state=a%3D%3D"]
                                     ["PUT" "blobs/uploads/0b5c-1" "_state=a%3D%3D&digest=sha256%3Aab"]
                                     ["PUT" "manifests/latest"]
                                     ["GET" (str "manifests/" digest)]
                                     ["GET" "tags/list" "n=2&last=v1"]
                                     ["GET" (str "referrers/" digest)]
                                     ["GET" (str "referrers/" digest) "artifactType=a%2Fb&n=2&last=sha256%3Aab"]]]
      (let [path (str "t/r/group/tool/" resource)]
        (is (= [(cond-> path query (str "?" query)) ["t/r/group/tool"]] (asked method path query)))))))

(deftest ^{:stratum 1} other-requests-are-unreadable-test
  (testing "given a request no push or pull makes → nil"
    (doseq [[method path query] [["DELETE" "t/r/app/manifests/latest"]
                                 ["GET" "_catalog"]
                                 ["GET" "t/r/../x/manifests/latest"]
                                 ["GET" "t/r/%2e%2e/x/manifests/latest"]
                                 ["GET" "t//r/manifests/latest"]
                                 ["GET" "T/r/manifests/latest"]
                                 ["PUT" "t/r/app/manifests/.."]
                                 ["PATCH" "t/r/app/blobs/uploads/.."]
                                 ["GET" "t/r/app/manifests/latest/"]
                                 ["GET" (str "t/r/" (str/join (repeat 300 "a")) "/manifests/latest")]
                                 ["GET" "t/r/app/tags/list" "n=%zz"]
                                 ["GET" "t/r/app/tags/list" "n=1&n=2"]]]
      (is (nil? (asked method path query)) (str method " " path " " query)))))

(deftest ^{:stratum 1} a-very-long-path-is-unreadable-test
  (testing "given a path far longer than any name → nil, before it is matched"
    (is (nil? (asked "GET" (str "t/r/" (str/join "-" (repeat 50000 "a")) "/manifests/latest"))))))

(deftest ^{:stratum 1} mounts-name-their-source-test
  (let [upload "t/r/app/blobs/uploads/"]
    (testing "given the repository a blob is mounted from → the request touches it too"
      (is (= [(str upload "?mount=sha256%3Aab&from=t%2Fr%2Fbase") ["t/r/app" "t/r/base"]]
             (asked "POST" upload "mount=sha256:ab&from=t/r/base"))))
    (testing "given a source that is not a repository's name → nil"
      (is (nil? (asked "POST" upload "mount=sha256:ab&from=t/r/../../x/base")))
      (is (nil? (asked "POST" upload "mount=sha256:ab&from="))))
    (testing "given two sources → nil"
      (is (nil? (asked "POST" upload "mount=sha256:ab&from=t/r/base&%66rom=x/y/base"))))
    (testing "given no source → an upload, with no mount"
      (is (= [upload ["t/r/app"]] (asked "POST" upload "mount=sha256:ab"))))))

(deftest ^{:stratum 1} unknown-parameters-are-dropped-test
  (testing "given parameters that mean nothing to a request → they are not forwarded"
    (is (= ["t/r/app/manifests/v1" ["t/r/app"]] (asked "GET" "t/r/app/manifests/v1" "from=x/y/z&debug=1"))))
  (testing "given a list's own cursor under another name → nil, not the first page again"
    (doseq [path ["t/r/app/tags/list" (str "t/r/app/referrers/" digest)]]
      (is (nil? (asked "GET" path "n=1&nextToken=ab"))))))
