(ns dk.simongray.elektrolyt.server-test
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [cognitect.transit :as transit]
            [dk.simongray.elektrolyt.server :as server]
            [dk.simongray.like-minded.store :as store]
            [dk.simongray.like-minded.store.webdav :as webdav]
            [dk.simongray.wary-fetch :as http]
            [dk.simongray.wary-fetch.proxy :as proxy]
            [io.pedestal.connector.test :refer [response-for]]
            [taoensso.telemere :as tel])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(def connector
  (server/connector {:port 8400 :client-dir "public"}))

(def page
  "The Accept header of a browser that opens a page."
  {"accept" "text/html,application/xhtml+xml,*/*;q=0.8"})

(deftest client-side-routes-test
  (let [index (slurp "public/index.html")]
    (testing "a client-side route gives a browser the app's index.html"
      (let [{:keys [status headers body]} (response-for connector :get "/"
                                                        :headers page)]
        (is (= 200 status))
        (is (= index body))
        (is (str/includes? (get headers "Content-Security-Policy")
                           "object-src 'none'"))
        (is (str/includes? (get headers "Content-Security-Policy")
                           "script-src 'self' 'unsafe-eval'")
            "with eval for a development build"))
      (is (not (str/includes? (-> (server/connector {:port 8400 :client-dir "public" :release? true})
                                  (response-for :get "/" :headers page)
                                  (get-in [:headers "Content-Security-Policy"]))
                              "unsafe-eval"))
          "but none for a release")
      (let [{:keys [status body]} (response-for connector :get "/search?q=x"
                                                :headers page)]
        (is (= 200 status))
        (is (= index body))))
    (testing "also at a path that ends in a slash"
      (doseq [path ["/library/" "/show/abc/"]]
        (let [{:keys [status body]} (response-for connector :get path
                                                  :headers page)]
          (is (= 200 status) path)
          (is (= index body) path))))
    (testing "but not a script that asks for anything other than HTML"
      (is (= 404 (:status (response-for connector :get "/library"
                                        :headers {"accept" "*/*"})))))))

(deftest files-test
  (testing "a file is served with the type of its name"
    (let [{:keys [status headers]} (response-for connector :get
                                                 "/css/app.css")]
      (is (= 200 status))
      (is (str/starts-with? (get headers "Content-Type") "text/css"))))
  (testing "which the browser checks with the server before it uses it again"
    (is (= "no-cache" (get-in (response-for connector :get "/css/app.css")
                              [:headers "Cache-Control"]))))
  (testing "but for a font, whose folder names its version"
    (let [{:keys [status headers]} (response-for connector :get
                                                 "/fonts/charis-7.000/Charis-Bold.woff2")]
      (is (= 200 status))
      (is (= "public, max-age=31536000, immutable" (get headers "Cache-Control")))))
  (testing "or a release's file named by its content"
    (is (= "public, max-age=31536000, immutable" (server/cache-control "/js/main.3f9a0c1d2e4b5a69.js")))
    (is (= "public, max-age=31536000, immutable" (server/cache-control "/css/app.3f9a0c1d2e4b5a69.css")))
    (is (= "no-cache" (server/cache-control "/js/main.js")))
    (is (= "no-cache" (server/cache-control "/index.html"))))
  (testing "a missing file is a 404, even for a browser"
    (is (= 404 (:status (response-for connector :get "/js/missing.js"
                                      :headers page)))))
  (testing "and so is a dotfile or a dot folder, with a slash or without"
    (doseq [path ["/.env" "/.git" "/.git/" "/.git/config" "/%2Egit/"]]
      (is (= 404 (:status (response-for connector :get path :headers page)))
          path))))

(deftest a-file-that-a-build-wrote-again
  (let [dir  (.toFile (Files/createTempDirectory "client" (make-array FileAttribute 0)))
        file (io/file dir "app.js")
        c    (server/connector {:port 8400 :client-dir (.getPath dir)})
        get! #(response-for c :get "/app.js" :headers %)]
    (try
      (spit file "old")
      (let [fetched (get! {})
            etag    (get-in fetched [:headers "ETag"])
            stamp   (.lastModified file)]
        (testing "a file has an ETag of its bytes, and no date in whole seconds"
          (is (string? etag))
          (is (nil? (get-in fetched [:headers "Last-Modified"]))))
        (testing "a file that the browser has is a 304"
          (is (= 304 (:status (get! {"if-none-match" etag})))))
        ;; written in the same second, or put back by an older build
        (spit file "new")
        (.setLastModified file stamp)
        (testing "a file that a build wrote again is sent again"
          (is (= [200 "new"] ((juxt :status :body) (get! {"if-none-match" etag})))))
        (testing "also to a browser that kept the date of the file it has"
          (is (= 200 (:status (get! {"if-modified-since" "Wed, 01 Jan 2031 00:00:00 GMT"})))))
        (testing "while a file that stays as it is is hashed once"
          (let [hashed (atom 0)
                hash   server/hashed-tag]
            (with-redefs [server/hashed-tag (fn [f] (swap! hashed inc) (hash f))]
              (dotimes [_ 3] (get! {}))
              (is (= 0 @hashed))))))
      (finally
        (run! io/delete-file (reverse (file-seq dir)))))))

(deftest proxy-test
  (testing "the proxy needs a URL"
    (is (= 400 (:status (response-for connector :get "/proxy")))))
  (testing "the proxy's answer says how long it waited for its turn and for the site"
    (is (re-matches #"queue;dur=\d+\.\d, upstream;dur=\d+\.\d"
                    (get-in (response-for connector :get "/proxy") [:headers "Server-Timing"]))))
  (testing "the proxy answers GET and HEAD alone"
    (is (= 405 (:status (response-for connector :post "/proxy")))))
  (testing "a request that waits too long for its turn fails as the proxy's"
    (let [held    (promise)
          handler (server/at-most 1 0 server/busy-proxy (fn [_] @held {:status 200}))
          first   (future (handler {}))
          _       (Thread/sleep 100)
          busy    (handler {})]
      (deliver held true)
      @first
      (is (= 503 (:status busy)))
      (is (re-matches #"queue;dur=\d+\.\d" (get-in busy [:headers "Server-Timing"]))
          "with the time it waited")
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"The server is busy"
                            (proxy/unproxied {:url "https://example.org/feed.xml"}
                                             (update busy :headers update-keys str/lower-case)))
          "rather than as a 503 from the site it asked, which would count against its feed"))))

(deftest artwork-test
  (testing "the thumbnails need a URL and a width from the list"
    (is (= 400 (:status (response-for connector :get "/artwork"))))
    (is (= 400 (:status (response-for connector :get "/artwork?url=https%3A%2F%2Fexample.org%2Fa.jpg&w=65")))))
  (testing "and they're for the app's own pages"
    (is (= 403 (:status (response-for connector :get "/artwork?url=https%3A%2F%2Fexample.org%2Fa.jpg&w=64"
                                      :headers {"sec-fetch-site" "cross-site"}))))))

(defn read-transit
  "The value of the transit JSON `s`."
  [s]
  (transit/read (transit/reader (io/input-stream (.getBytes ^String s "UTF-8")) :json)))

(deftest server-info-test
  (testing "the page reads what the server offers as transit"
    (let [{:keys [status headers body]} (response-for connector :get "/api/server")]
      (is (= 200 status))
      (is (= "application/transit+json" (get headers "Content-Type")))
      (is (= {:podcastindex? false :sync-folder? false} (read-transit body)))))
  (testing "and the server signs for the Podcast Index with its credentials"
    (let [signing (server/connector {:port         8400
                                     :client-dir   "public"
                                     :podcastindex {:key "K" :secret "S"}})]
      (is (= {:podcastindex? true :sync-folder? false}
             (read-transit (:body (response-for signing :get "/api/server"))))))))

(deftest secrets-test
  (let [file (doto (java.io.File/createTempFile "secrets" ".edn")
               (.deleteOnExit))]
    (spit file (pr-str {:podcastindex {:key "the-key" :secret "the-secret"}
                        :other        {:token "not this one"}}))
    (let [credentials (server/podcastindex-credentials (str file))]
      (testing "the credentials of the Podcast Index, and nothing else"
        (is (= #{:key :secret} (set (keys credentials))))
        (is (= "the-key" (:key credentials))))
      (testing "with the secret hidden from what prints"
        (is (not (str/includes? (pr-str credentials) "the-secret")))
        (is (str/includes? (pr-str credentials) "#<secret>"))))
    (is (nil? (server/podcastindex-credentials "no/such/file.edn")))
    (is (nil? (server/podcastindex-credentials nil)))))

(defn read-logged
  "The credentials in a temporary secrets file that holds the text `s`, the
  path of the file and the signals that reading it logs."
  [s]
  (let [file (str (doto (java.io.File/createTempFile "secrets" ".edn")
                    (.deleteOnExit)
                    (spit s)))
        {:keys [value signals]} (tel/with-signals true
                                  (server/podcastindex-credentials file))]
    {:credentials value :file file :signals signals}))

(deftest secrets-that-cant-be-read-test
  (doseq [s ["{:podcastindex {:key \"K\""
             "#unknown/tag {}"
             "{:podcastindex {:key \"K\" :secret 1secret}}"]]
    (let [{:keys [credentials file signals]} (read-logged s)]
      (testing "a file that isn't EDN means no credentials, and a warning that names it"
        (is (nil? credentials) s)
        (is (= [:warn] (map :level signals)) s)
        (is (str/includes? (:msg_ (first signals)) file) s))
      (testing "but not what the reader quotes of it, e.g. a secret without quotes"
        (is (not (str/includes? (pr-str signals) "1secret")) s)))))

(deftest credentials-without-a-key-or-a-secret-test
  (doseq [podcastindex ["abc" {} {:key "K"} {:secret "S"}
                        {:key "K" :secret " "} {:key "" :secret "S"}
                        {:key "K" :secret 5}]]
    (let [{:keys [credentials file signals]} (read-logged (pr-str {:podcastindex podcastindex}))]
      (testing "credentials that the Podcast Index would refuse count as none, with a warning"
        (is (nil? credentials) (pr-str podcastindex))
        (is (= [:warn] (map :level signals)) (pr-str podcastindex))
        (is (str/includes? (:msg_ (first signals)) file)))
      (testing "a warning that doesn't show the secret"
        (is (not (str/includes? (pr-str signals) "\"S\""))))))
  (testing "while a file without the Podcast Index logs nothing"
    (is (= {:credentials nil :signals nil}
           (dissoc (read-logged (pr-str {:other {:token "T"}})) :file)))))

(deftest refusals-test
  (testing "a name other than localhost is refused"
    (is (= 403 (:status (response-for connector :get "/"
                                      :headers {"host" "evil.example"})))))
  (testing "a write from another site is refused"
    (is (= 403 (:status (response-for connector :post "/proxy"
                                      :headers {"sec-fetch-site"
                                                "cross-site"})))))
  (testing "also over plain HTTP, where a browser sends only the Origin"
    (let [post! #(:status (response-for connector :post "/proxy"
                                        :headers (merge {"host" "localhost:8400"} %)))]
      (is (= 403 (post! {"origin" "http://evil.example"})))
      (is (= 403 (post! {"origin" "http://localhost:9000"})) "another port is another origin")
      (is (= 403 (post! {"origin" "null"})))
      (is (not= 403 (post! {"origin" "http://localhost:8400"})) "the app's own page")
      (is (not= 403 (post! {"origin" "http://LOCALHOST:8400"})))
      (is (not= 403 (post! {"origin"           "https://pi.example.ts.net:8443"
                            "x-forwarded-host" "pi.example.ts.net:8443"}))
          "behind a proxy that passes the page's name on")
      (is (not= 403 (post! {})) "and a client that's no browser"))))

(deftest a-request-that-throws
  (let [answered ((:error server/errors)
                  {:request {:request-method :post
                             :uri            "/api/2/episodes/simon.json"
                             :headers        {"authorization" "Basic c2ltb246eA=="}}}
                  (ex-info "It threw" {}))]
    (is (= 500 (get-in answered [:response :status])))
    (is (not (str/includes? (pr-str (:response answered)) "c2ltb246eA==")))
    (is (nil? (server/reported {} (ex-info "It threw" {})))
        "so that Pedestal logs nothing of the request itself")
    (is (nil? (server/reported {} (ex-info "Sending" {} (java.io.IOException. "Connection reset by peer")))))))

(deftest names-test
  (let [named (server/connector {:port       8400
                                 :client-dir "public"
                                 :names      #{"pi.example.ts.net"}})
        get!  #(:status (response-for named :get "/" :headers (merge page %)))]
    (testing "the server answers to a name that it's given, e.g. on a tailnet"
      (is (= 200 (get! {"host" "pi.example.ts.net:8443"}))))
    (testing "but to no other"
      (is (= 403 (get! {"host" "evil.example"}))))
    (testing "and not to the public internet through Tailscale Funnel"
      (is (= 403 (get! {"host"                     "pi.example.ts.net"
                        "tailscale-funnel-request" "?1"}))))))

(defn through
  "A stand-in for the HTTP client of like-minded's WebDAV store that sends
  each request map through the connector `c` and returns the response in
  the client's shape."
  [c]
  (fn [request]
    (let [{:keys [method url headers body]} (http/revealed request)
          path     (str/replace url #"^https?://[^/]+" "")
          headers  (update-keys headers str/lower-case)
          response (apply response-for c method path
                          (concat (when body [:body body])
                                  (when headers [:headers headers])))]
      (update response :headers
              #(into {} (map (fn [[k v]] [(str/lower-case k) [v]])) %)))))

(deftest sync-folder-test
  (let [dir     (.toFile (Files/createTempDirectory "sync" (make-array FileAttribute 0)))
        syncing (server/connector {:port 8400 :client-dir "public" :sync-dir (str dir)})
        dav     (webdav/store "http://localhost:8400/dav/")]
    (try
      (testing "the server reports that it keeps a sync folder"
        (is (true? (:sync-folder? (read-transit (:body (response-for syncing :get "/api/server")))))))
      (testing "which like-minded's WebDAV store reads and writes"
        (with-redefs [http/send! (through syncing)]
          (let [{:keys [ok? checks]} (store/check! dav)]
            (is ok?)
            (is (every? :ok? checks) (pr-str (remove :ok? checks))))
          ((:put dav) "phone.json" "{}" {})
          (is (= ["phone.json"] (map :name ((:list dav)))))))
      (testing "with its documents in the folder"
        (is (= "{}" (slurp (io/file dir "phone.json")))))
      (testing "but not for a page of another site"
        (is (= 403 (:status (response-for syncing :put "/dav/phone.json"
                                          :headers {"sec-fetch-site" "cross-site"}
                                          :body "{}")))))
      (finally
        (run! io/delete-file (reverse (file-seq dir))))))
  (testing "a server without a sync folder has no /dav/"
    (is (= 404 (:status (response-for connector :propfind "/dav/"))))))

(deftest listener-folder-test
  (is (= "simon@example.com" (server/listener-folder " Simon@Example.com ")))
  (is (= "a%2f..%2fb" (server/listener-folder "a/../b")) "no way out of the sync folder")
  (is (= "%2e." (server/listener-folder "..")))
  (is (= "%c3%a6ble" (server/listener-folder "Æble")) "bytes outside the safe ones, as UTF-8")
  (is (= "a%25b" (server/listener-folder "a%b")) "so that an encoded name is never another's plain one")
  (is (nil? (server/listener-folder "  ")))
  (is (nil? (server/listener-folder nil)))
  (is (nil? (server/listener-folder (apply str (repeat 201 "a")))) "too long for a file name"))

(deftest a-sync-folder-for-each-listener
  (let [dir     (.toFile (Files/createTempDirectory "sync" (make-array FileAttribute 0)))
        serving (server/connector {:port            8400
                                   :client-dir      "public"
                                   :sync-dir        (str dir)
                                   :listener-header "x-listener"})
        as      (fn [name] {"x-listener" name})
        info    (fn [headers]
                  (read-transit (:body (response-for serving :get "/api/server" :headers headers))))
        store   (fn [name]
                  (webdav/store (str "http://localhost:8400" (:sync-path (info (as name))))))
        ;; the proxy in front, which names the listener in each request
        through (fn [c name]
                  (let [send (through c)]
                    #(send (update % :headers merge (as name)))))]
    (try
      (testing "the server tells a listener their name and the address of their folder"
        (let [{:keys [listener sync-path sync-folder?]} (info (as "Alice@example.com"))]
          (is (true? sync-folder?))
          (is (= "Alice@example.com" listener))
          (is (re-matches #"/dav/[0-9a-f]{16}/" sync-path))
          (is (not= sync-path (:sync-path (info (as "bob@example.com")))))))
      (testing "and keeps no folder for a request that names nobody"
        (is (= {:podcastindex? false :sync-folder? false :listeners? true} (info {})))
        (is (= 403 (:status (response-for serving :propfind "/dav/")))))
      (testing "each listener's documents are in a folder of their own"
        (with-redefs [http/send! (through serving "alice@example.com")]
          (let [dav (store "alice@example.com")]
            (is (:ok? (store/check! dav)))
            ((:put dav) "phone.json" "{}" {})
            (is (= ["phone.json"] (map :name ((:list dav)))))))
        (with-redefs [http/send! (through serving "bob@example.com")]
          (is (= [] (map :name ((:list (store "bob@example.com")))))))
        (is (= "{}" (slurp (io/file dir "alice@example.com" "phone.json")))))
      (testing "the address of another listener's folder is refused"
        (let [alices (:sync-path (info (as "alice@example.com")))]
          (is (= 403 (:status (response-for serving :get (str alices "phone.json")
                                            :headers (as "bob@example.com")))))
          (is (= 403 (:status (response-for serving :get (str alices "phone.json")))))
          (is (= 200 (:status (response-for serving :get (str alices "phone.json")
                                            :headers (as "alice@example.com")))))
          (testing "for a write, a deletion and a move into it too"
            (is (= 403 (:status (response-for serving :put (str alices "phone.json")
                                              :headers (as "bob@example.com") :body "{:bob 1}"))))
            (is (= 403 (:status (response-for serving :delete (str alices "phone.json")
                                              :headers (as "bob@example.com")))))
            (let [bobs (:sync-path (info (as "bob@example.com")))]
              (response-for serving :put (str bobs "tablet.json")
                            :headers (as "bob@example.com") :body "{:bob 1}")
              (is (not= 201 (:status (response-for serving :move (str bobs "tablet.json")
                                                   :headers (assoc (as "bob@example.com")
                                                                   "destination" (str "http://localhost:8400" alices "phone.json")
                                                                   "overwrite"   "T")))))
              (is (= "{}" (slurp (io/file dir "alice@example.com" "phone.json")))
                  "which leave her document as it was")))))
      (finally
        (run! io/delete-file (reverse (file-seq dir)))))))

(deftest a-server-that-wont-start
  (let [dir (.toFile (Files/createTempDirectory "sync" (make-array FileAttribute 0)))]
    (try
      (testing "a header that names the listener is believed only behind the proxy"
        (is (nil? (server/refusal {:listener-header "x-listener"})))
        (is (nil? (server/refusal {:listener-header "x-listener" :host "127.0.0.1"})))
        (is (re-find #"ELEKTROLYT_PROXY_ONLY"
                     (server/refusal {:listener-header "x-listener" :host "0.0.0.0"})))
        (is (nil? (server/refusal {:listener-header "x-listener" :host "0.0.0.0" :proxy-only? true})))
        (is (nil? (server/refusal {:host "0.0.0.0"})) "which a server without one doesn't need"))
      (testing "a sync folder with a folder for each listener needs the header"
        (is (nil? (server/refusal {:sync-dir (str dir)})))
        (is (nil? (server/refusal {:sync-dir (str (io/file dir "not-there-yet"))})))
        (.mkdirs (io/file dir "alice@example.com"))
        (.mkdirs (io/file dir ".stversions"))
        (spit (io/file dir "desktop.edn") "{}")
        (spit (io/file dir ".stversions" "desktop~20261226-120000.edn") "{}")
        (is (nil? (server/refusal {:sync-dir (str dir)}))
            "which an empty folder inside it isn't, nor a hidden one of a sync client")
        (spit (io/file dir "alice@example.com" "phone.edn") "{}")
        (is (re-find #"ELEKTROLYT_LISTENER_HEADER" (server/refusal {:sync-dir (str dir)})))
        (is (nil? (server/refusal {:sync-dir (str dir) :listener-header "x-listener"})))
        (is (thrown-with-msg? clojure.lang.ExceptionInfo #"holds a folder for each listener"
                              (server/start! {:sync-dir (str dir)}))))
      (finally
        (run! io/delete-file (reverse (file-seq dir)))))))

(deftest settings-test
  (testing "a listener's own server has a release of the app and a sync folder"
    (is (= {:client-dir "target/release" :release? true :sync-dir ".cache/sync" :names #{}}
           (server/settings {}))))
  (testing "with the names, the port and the address from the environment"
    (is (= {:names #{"pi.example.ts.net" "other"} :port 8401 :host "0.0.0.0"}
           (select-keys (server/settings {"ELEKTROLYT_NAMES" " pi.example.ts.net, ,other"
                                          "ELEKTROLYT_PORT"  "8401"
                                          "ELEKTROLYT_HOST"  "0.0.0.0"})
                        [:names :port :host]))))
  (testing "and the header that names the listener"
    (is (= "Tailscale-User-Login"
           (:listener-header (server/settings {"ELEKTROLYT_LISTENER_HEADER" "Tailscale-User-Login"})))))
  (testing "a blank variable counts as none"
    (is (= (server/settings {})
           (server/settings {"ELEKTROLYT_NAMES" " " "ELEKTROLYT_PORT" "" "ELEKTROLYT_LISTENER_HEADER" " "}))))
  (testing "and a port that isn't a number throws"
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"ELEKTROLYT_PORT is not a port number"
                          (server/settings {"ELEKTROLYT_PORT" "eighty"})))))
