;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.registry-http-test
  "Where a client finishes an upload, for each form of the address that a
   registry may give, and where it sends its login."
  (:require
   [ai.miniforge.hosting-target.registry-http :as sut]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} an-upload-ends-where-the-registry-said-test
  (doseq [[given location expected]
          [["a path" "/v2/app/blobs/uploads/1" "http://registry:5000/v2/app/blobs/uploads/1?digest=sha256:ab"]
           ["a path with a query" "/v2/app/blobs/uploads/1?_state=s%3D" "http://registry:5000/v2/app/blobs/uploads/1?_state=s%3D&digest=sha256:ab"]
           ["a path from where uploads begin" "1" "http://registry:5000/v2/app/blobs/uploads/1?digest=sha256:ab"]
           ["a whole address" "https://uploads.registry/1" "https://uploads.registry/1?digest=sha256:ab"]]]
    (testing (str "given " given " → the digest is added to it, and nothing in it changes")
      (is (= expected (sut/upload-uri "http://registry:5000/v2/app/blobs/uploads/" location "sha256:ab"))))))

(deftest ^{:stratum 0} a-login-stays-at-its-origin-test
  (doseq [[given uri other sent] [["the same address" "http://registry:5000/v2/" "http://registry:5000/upload" :login]
                                  ["the same host in capitals, its port spelled out" "https://registry/v2/" "HTTPS://Registry:443/upload" :login]
                                  ["another host" "http://registry:5000/v2/" "http://uploads:5000/upload" nil]
                                  ["another port" "http://registry:5000/v2/" "http://registry:5001/upload" nil]
                                  ["no TLS" "https://registry/v2/" "http://registry/upload" nil]]]
    (testing (str "given " given " → the login is " (if sent "sent" "not sent"))
      (is (= sent (sut/credential-at :login uri other))))))
