(ns dk.simongray.elektrolyt.server
  "The app's server, which serves the app's files, the proxy through which
  the app fetches feeds, and thumbnails of artwork, all on one origin.
  It can also serve a folder at /dav/ that the listener's devices sync
  through.

  It listens on localhost alone by default, since it checks no credentials
  and the proxy fetches any public URL. To open it to a private network,
  put a reverse proxy in front of it, e.g. Tailscale Serve, and add the
  machine's name on that network to :names. With the Podcast Index's
  credentials, the proxy signs the requests to it, so that the secret
  stays on the server."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [cognitect.transit :as transit]
            [dk.simongray.like-minded.store.folder :as folder]
            [dk.simongray.like-minded.store.webdav.server :as webdav-server]
            [dk.simongray.podcast.directory.podcastindex :as podcastindex]
            [dk.simongray.podcast.util.client :as client]
            [dk.simongray.podcast.util.ring :as ring]
            [dk.simongray.elektrolyt.server.artwork :as artwork]
            [dk.simongray.elektrolyt.server.device :as device]
            [dk.simongray.elektrolyt.server.release :as release]
            [dk.simongray.elektrolyt.server.timing :as timing]
            [dk.simongray.wary-fetch.proxy :as proxy]
            [dk.simongray.wary-fetch.secret :as secret]
            [io.pedestal.connector :as conn]
            [io.pedestal.http.jetty :as jetty]
            [io.pedestal.http.ring-middlewares :as ring-middlewares]
            [io.pedestal.http.secure-headers :as secure-headers]
            [io.pedestal.interceptor :as interceptor]
            [io.pedestal.service.interceptors :as interceptors]
            [io.pedestal.service.resources :as resources]
            [taoensso.telemere :as tel])
  (:import [java.io ByteArrayOutputStream]
           [java.nio.file Files LinkOption]
           [java.security MessageDigest]
           [java.util HexFormat Locale]
           [java.util.concurrent Semaphore TimeUnit]))

(defn refused
  "The 403 response that refuses a request with `message`."
  [message]
  (ring/text-response 403 message))

;; Pedestal logs the whole context of a request that threw, with its
;; headers, e.g. the credentials that a gpodder app sends. Its own source
;; says that an app should catch and log exceptions in an interceptor. An
;; exception that reaches Pedestal's outermost interceptor, e.g. while
;; the answer is written, is logged the same way unless the connector's
;; :exception-analyzer returns nil for it.
;; https://github.com/pedestal/pedestal/blob/master/servlet/src/io/pedestal/http/impl/servlet_interceptor.clj
(defn reported
  "Log the exception `e` of the request in `context` with the request's
  method and path alone, and return nil. An I/O exception isn't logged,
  since it's a client that went away before it had its answer."
  [{:keys [request] :as context} e]
  (when-not (instance? java.io.IOException (last (take-while some? (iterate ex-cause e))))
    (tel/log! {:level :error :id :server/request-failed
               :error (or (ex-cause e) e)
               :data  (select-keys request [:request-method :uri])}
              "The server couldn't answer a request")))

(def errors
  "An interceptor that answers a request that threw with a 500, and logs
  the exception as reported does."
  (interceptor/interceptor
   {:name  ::errors
    :error (fn [context e]
             (reported context e)
             (assoc context :response
                    (ring/text-response 500 "The server couldn't answer the request.")))}))

(defn known-names
  "An interceptor that refuses a request whose Host header names anything
  but this machine or one of the `names`, so that a web page can't reach
  the server by DNS rebinding."
  [names]
  (interceptor/interceptor
   {:name  ::known-names
    :enter (fn [{:keys [request] :as context}]
             (if (ring/addressed-to? request names)
               context
               (let [host    (ring/host-name (get-in request [:headers "host"]))
                     message (str "The server doesn't answer to the name "
                                  host ".")]
                 (assoc context :response (refused message)))))}))

;; Tailscale Serve names the tailnet's user in Tailscale-User-Login, and
;; removes that header from a request that already has it. A reverse proxy
;; with a login of its own can name its user in a header the same way.
;; The value becomes a folder's name, so every byte that could mean
;; something in a path is encoded.
;; https://tailscale.com/kb/1312/serve#identity-headers
(defn listener-folder
  "The name of the sync folder of the listener whom the proxy's header
  names `s`, or nil if `s` is blank or too long for a file name.

  The folder's name is `s` in lower case, with every byte percent-encoded
  that isn't a letter a to z, a digit, or one of the four characters in
  \"@._-\", and with a leading dot encoded too. So no name leads out of
  the sync folder, and two names share a folder only if they differ in
  nothing but their case."
  [s]
  (when-let [s (some-> s str/trim (.toLowerCase Locale/ROOT) not-empty)]
    (let [encoded (->> (.getBytes ^String s "UTF-8")
                       (map (fn [b]
                              (let [c (char (bit-and b 0xff))]
                                (if (re-matches #"[a-z0-9@._-]" (str c))
                                  c
                                  (format "%%%02x" (bit-and b 0xff))))))
                       (apply str))
          encoded (str/replace encoded #"^\." "%2e")]
      (when (<= (count encoded) 200)
        encoded))))

;; A page that still holds one listener's library must not sync it into
;; another's folder, e.g. a tab left open while someone else logged in at
;; the proxy. So each listener's folder has an address of its own, which
;; the page gets from /api/server, and a request for another listener's
;; address is refused. The address has a hash, so that no name is in it.
(defn folder-token
  "The start of the SHA-256 of the name `folder` of a listener's sync
  folder, in hex. It's the part of the folder's address that differs from
  one listener to the next."
  [folder]
  (-> (MessageDigest/getInstance "SHA-256")
      (.digest (.getBytes ^String folder "UTF-8"))
      (->> (.formatHex (HexFormat/of)))
      (subs 0 16)))

;; Tailscale Serve removes a Tailscale-Funnel-Request header that a client
;; sends and sets its own on the requests that come through Funnel
;; https://tailscale.com/kb/1312/serve
(def no-funnel
  "An interceptor that refuses a request that Tailscale Funnel forwards
  from the public internet, since the server checks no credentials."
  (interceptor/interceptor
   {:name  ::no-funnel
    :enter (fn [{:keys [request] :as context}]
             (if (get-in request [:headers "tailscale-funnel-request"])
               (let [message "The server doesn't answer the public internet."]
                 (assoc context :response (refused message)))
               context))}))

;; Fetch Metadata Request Headers, W3C Working Draft of 2021-03-29. A
;; browser sets them only on a request to a potentially trustworthy URL,
;; so not over plain HTTP to a home server's name. It sends Origin with
;; every request that's neither a GET nor a HEAD, so the Origin is
;; compared with the name that the request was sent to. A proxy in front
;; may pass that name on in X-Forwarded-Host.
;; https://www.w3.org/TR/fetch-metadata/#sec-fetch-site-header
;; https://fetch.spec.whatwg.org/#origin-header
;; https://cheatsheetseries.owasp.org/cheatsheets/Cross-Site_Request_Forgery_Prevention_Cheat_Sheet.html#using-standard-headers-to-verify-origin
(defn- foreign?
  "Whether the `headers` of a request say that a page of another origin
  sent it."
  [{:strs [sec-fetch-site origin host x-forwarded-host]}]
  (or (contains? #{"cross-site" "same-site"} sec-fetch-site)
      (and (some? origin)
           (not (contains? (set (keep #(some-> % str/lower-case)
                                      [host x-forwarded-host]))
                           (some-> (re-find #"(?i)^https?://(.+)$" origin)
                                   second
                                   str/lower-case))))))

(def same-origin-writes
  "An interceptor that refuses a write from a page of another origin, e.g.
  another site's form that posts here. Clients other than browsers send
  neither Sec-Fetch-Site nor Origin, so their writes get through."
  (interceptor/interceptor
   {:name  ::same-origin-writes
    :enter (fn [{{:keys [headers request-method]} :request :as context}]
             (if (and (foreign? headers)
                      (not (#{:get :head :options} request-method)))
               (let [message "The server takes no writes from other sites."]
                 (assoc context :response (refused message)))
               context))}))

(def folders
  "An interceptor that rewrites a path that ends in a slash to its
  folder's index.html, so that the content type comes from the file name.
  It rewrites /dav/, the sync folder, to /dav instead, since the router
  doesn't match a trailing slash, and leaves every path below /dav/ as it
  is, e.g. a listener's folder."
  (interceptor/interceptor
   {:name  ::folders
    :enter (fn [context]
             (update context :request
                     (fn [{:keys [uri] :as request}]
                       (cond
                         (= "/dav/" uri)
                         (assoc request :uri "/dav" :path-info "/dav")

                         (str/starts-with? uri "/dav/")
                         request

                         (str/ends-with? uri "/")
                         (let [index (str uri "index.html")]
                           (assoc request :uri index :path-info index))

                         :else
                         request))))}))

;; The rules of connect-history-api-fallback, which webpack's dev server
;; uses, but without */*, so that a script that fetches a missing path
;; gets a 404
(defn client-side-route?
  "Whether the Ring `request` is for a page of the app rather than a file:
  a GET or a HEAD of a path without a file extension, from a client that
  accepts HTML."
  [{:keys [request-method uri headers] :as request}]
  (boolean (and (#{:get :head} request-method)
                (not (re-find #"\.[^/]*$" uri))
                (some->> (get headers "accept") (re-find #"text/html")))))

(defn index-fallback
  "An interceptor that answers a request for a page of the app with the
  index.html in `client-dir` when nothing else has, so that the app's
  router can show the page. It looks at the request as it arrived, before
  folders adds index.html to a path that ends in a slash."
  [client-dir]
  (interceptor/interceptor
   {:name  ::index-fallback
    :enter #(assoc % ::request (:request %))
    :leave (fn [{::keys [request] :keys [response] :as context}]
             (let [index (io/file client-dir "index.html")
                   body  (when (= :get (:request-method request)) index)]
               (cond-> context
                 (and (nil? response)
                      (client-side-route? request)
                      (.isFile index))
                 (assoc :response
                        (ring/response 200 "text/html; charset=utf-8"
                                       body)))))}))

(def no-dotfiles
  "An interceptor that answers 404 for a file or folder whose name starts
  with a dot, e.g. a .env or a .git that a build left in the app's folder."
  (interceptor/interceptor
   {:name  ::no-dotfiles
    :enter (fn [{:keys [request] :as context}]
             (if (re-find #"(?i)/(\.|%2e)" (:uri request))
               (assoc context :response {:status  404
                                         :headers {}
                                         :body    "Not Found"})
               context))}))

;; RFC 9111, sections 4.2.2 and 5.2.2.4: without no-cache, a browser may
;; judge a file fresh by itself and run an older build's code. RFC 8246: a
;; font's folder is named for its version, and a release's scripts and
;; stylesheets by their content, so another version has another URL, and
;; such a file is kept for a year without a question.
;; https://www.rfc-editor.org/rfc/rfc8246
(defn cache-control
  "The Cache-Control of the app's file at `uri`: immutable for a font or a
  file named by its content, and else no-cache, so that the browser checks
  with the server first."
  [uri]
  (if (or (str/starts-with? uri "/fonts/") (release/content-named? uri))
    "public, max-age=31536000, immutable"
    "no-cache"))

(def revalidated
  "An interceptor that has the browser check with the server before it uses
  a cached file, which costs a 304 when the file hasn't changed, but for a
  font."
  (interceptor/interceptor
   {:name  ::revalidated
    :leave (fn [{:keys [request response] :as context}]
             (cond-> context
               response (assoc-in [:response :headers "Cache-Control"]
                                  (cache-control (:uri request)))))}))

(defn hashed-tag
  "The ETag of the bytes in `file`: the start of their SHA-256, quoted."
  [^java.io.File file]
  (let [digest (.digest (MessageDigest/getInstance "SHA-256")
                        (Files/readAllBytes (.toPath file)))]
    (str "\"" (subs (.formatHex (HexFormat/of) digest) 0 32) "\"")))

(defonce ^{:doc "The ETag of each of the app's files, by its canonical path,
  with the version of the file that it's of, as file-version gives it."}
  file-tags
  (atom {}))

;; POSIX, stat: a file's status changes at each write, and at each change
;; of its times, so a build put back with its older time and length is
;; another version still
(defn file-version
  "The version of `file`: its last modification, its length and the last
  change of its status, or nil where the system doesn't give the last, e.g.
  on Windows."
  [^java.io.File file]
  (try
    [(.lastModified file)
     (.length file)
     (str (Files/getAttribute (.toPath file) "unix:ctime" (make-array LinkOption 0)))]
    (catch UnsupportedOperationException _
      nil)))

;; A page loads some 16 MB of files in dev, each read whole to hash it at
;; every request, 304s too
(defn file-tag
  "The ETag of the bytes in `file`, as hashed-tag gives it, worked out once
  for each version of the file, or each time where its version is unknown."
  [^java.io.File file]
  (let [path    (.getCanonicalPath file)
        version (file-version file)
        kept    (get @file-tags path)]
    (if (and version (= version (:version kept)))
      (:tag kept)
      (let [tag (hashed-tag file)]
        (when version
          (swap! file-tags assoc path {:version version :tag tag}))
        tag))))

;; RFC 9110, sections 8.8.3 and 13.2.2: Last-Modified counts whole
;; seconds, so If-Modified-Since would get a 304 for a file rebuilt within
;; the same second, or for an older build put back
(defn tagged
  "An interceptor that gives a response with a file in `client-dir` an
  ETag of its bytes in place of its Last-Modified."
  [client-dir]
  (interceptor/interceptor
   {:name  ::tagged
    :leave (fn [{:keys [request response] :as context}]
             (let [file (io/file client-dir (str/replace (:uri request) #"^/+" ""))]
               (cond-> context
                 (and (= 200 (:status response)) (.isFile file))
                 (update-in [:response :headers]
                            #(-> (dissoc % "Last-Modified")
                                 (assoc "ETag" (file-tag file)))))))}))

(defn client-routes
  "The routes of the app's files in `client-dir`, each served with an ETag
  of its bytes, though never a dotfile."
  [client-dir]
  ;; read on each request, since shadow-cljs rewrites the files. The
  ;; interceptors leave in reverse order, so the ETag is set before
  ;; not-modified checks it
  (resources/file-routes {:file-root    (.getPath (io/file client-dir))
                          :cache?       false
                          :interceptors [no-dotfiles
                                         revalidated
                                         (ring-middlewares/content-type)
                                         (ring-middlewares/not-modified)
                                         (tagged client-dir)]}))

;; RFC 9209, sections 2 and 2.3.12: the proxy's own failure, which the
;; page's wary-fetch reads as one, rather than as the 503 of the site that
;; it asked, which would count against that site's feed
(def busy-proxy
  "The headers of a 503 from the proxy when it's busy."
  {"Retry-After"  "5"
   "Proxy-Status" "wary-fetch; error=connection_limit_reached; details=\"The server is busy\""})

(defn at-most
  "The Ring `handler` answering at most `n` requests at once. A request
  that waits `seconds` for its turn gets a 503 with the `busy` headers.
  The wait goes in each response's Server-Timing as queue."
  [n seconds busy handler]
  (let [turns (Semaphore. n true)]
    (timing/with-timing
     (fn [request]
       (if (timing/timed "queue"
                         #(.tryAcquire turns (long seconds) TimeUnit/SECONDS))
         (try
           (handler request)
           (finally
             (.release turns)))
         (ring/text-response
          503 "The server is busy. Try again in a few seconds."
          busy))))))

(defn read-secrets
  "The EDN in the file `secrets`, or nil when there's no such file. It
  returns nil for a file that isn't EDN too, and logs a warning that names
  the file, so that the server still starts."
  [secrets]
  (when (and secrets (.isFile (io/file secrets)))
    (try
      (edn/read-string (slurp secrets))
      ;; without the exception, whose message can quote the text that the
      ;; reader stopped at, e.g. a secret without quotes
      (catch Exception _
        (tel/log! {:level :warn :id :server/secrets-failed
                   :data  {:file (str secrets)}}
                  (str "The secrets in " secrets " couldn't be read"))))))

(defn podcastindex-credentials
  "The Podcast Index's :key and :secret under :podcastindex in the EDN file
  `secrets`, or nil without them. The secret is hidden with wary-fetch, so
  that it prints as #<secret>.

  Each must be a string that isn't blank, since the Podcast Index refuses
  a request without them, and a :podcastindex that lacks one logs a
  warning that names the file."
  [secrets]
  (let [credentials (:podcastindex (read-secrets secrets))]
    (if (every? #(and (string? %) (not (str/blank? %)))
                ((juxt :key :secret) credentials))
      (-> (select-keys credentials [:key :secret])
          (update :secret secret/hide))
      (when (some? credentials)
        (tel/log! {:level :warn :id :server/credentials-incomplete
                   :data  {:file (str secrets)}}
                  (str "The Podcast Index needs a :key and a :secret in "
                       secrets))))))

(defn transit-json
  "The value `x` written as transit in JSON."
  [x]
  (let [out (ByteArrayOutputStream.)]
    (transit/write (transit/writer out :json) x)
    (.toString out "UTF-8")))

(defn listener
  "The listener who sent `request`, by the value of the header
  `listener-header`, as a map of the :name that the proxy gave, the :folder
  of their documents and the :path of that folder's address. It's nil
  without the header or with a name that makes no folder."
  [request listener-header]
  (let [name (some-> (get-in request [:headers listener-header]) str/trim)]
    (when-let [folder (listener-folder name)]
      {:name   name
       :folder folder
       :path   (str "/dav/" (folder-token folder) "/")})))

(defn server-info
  "The handler of what the server offers the app, as transit. It's made
  from the Podcast Index credentials `podcastindex`, the sync folder
  `sync-dir`, the header `listener-header` that names the listener, and
  `devices`, the registry of the server's own devices. Each can be nil.

  - :podcastindex?, whether it can sign requests to the Podcast Index
  - :sync-folder?, whether it keeps a sync folder for whoever asks
  - :listeners?, whether it keeps a sync folder for each listener
  - :listener and :sync-path, the name of the listener who asks and the
    address of their sync folder, on such a server
  - :gpodder?, whether it serves the gpodder API over that folder, and
    :own-devices, the ids of the server's own two devices there"
  [podcastindex sync-dir listener-header devices]
  (fn [request]
    (let [{:keys [name path folder]} (when listener-header
                                       (listener request listener-header))
          folder  (cond
                    (nil? sync-dir)       nil
                    (nil? listener-header) ""
                    :else                 folder)
          ;; no device for a folder with sealed documents
          device  (try
                    (and devices folder (device/device! devices folder))
                    (catch Exception e
                      (tel/log! {:level :warn :id :device/unavailable :error e}
                                "The server's device couldn't be made")
                      nil))]
      {:status  200
       ;; never one listener's answer for another
       :headers {"Content-Type"  "application/transit+json"
                 "Cache-Control" "no-store"}
       :body    (transit-json
                 (cond-> {:podcastindex? (some? podcastindex)
                          :sync-folder?  (some? folder)}
                   listener-header     (assoc :listeners? true)
                   (and folder name)   (assoc :listener name :sync-path path)
                   device              (assoc :gpodder?    true
                                              :own-devices (set (vals (:ids device))))))})))

(defn sync-folders
  "The WebDAV handler of the sync folders in `sync-dir`, one for each
  listener that the header `listener-header` names. A listener's folder is
  served at the address that server-info gives them. A request without
  the header, or for another listener's address, is refused."
  [sync-dir listener-header]
  (fn [{:keys [uri] :as request}]
    (let [{:keys [folder path]} (listener request listener-header)]
      (if (and path (str/starts-with? (str uri "/") path))
        ((webdav-server/handler (folder/store (str (io/file sync-dir folder))) path)
         request)
        (refused "The server doesn't know whose sync folder that is.")))))

(defn routes
  "The routes of the proxy, the thumbnails of artwork and /api/server,
  made from `podcastindex`, `artwork-dir`, `sync-dir`, `listener-header`
  and `devices`, each of which can be nil.

  - `podcastindex`, the credentials of the Podcast Index
  - `artwork-dir`, the folder where the thumbnails are kept
  - `sync-dir`, the sync folder, which the routes of /dav/ then serve
    over WebDAV
  - `listener-header`, the header that names the listener, so that /dav/
    serves a folder inside the sync folder for each one
  - `devices`, the registry of the server's own devices, so that the
    routes of /api/2/ serve the gpodder API

  The proxy holds up to four bodies of 32 MB at once, and the thumbnails'
  handler four artworks of up to 20 MB, of which it decodes two, each into
  some 20 MB more. That's about 250 MB in all, so they fit in a heap of
  320 MB."
  [podcastindex artwork-dir sync-dir listener-header devices]
  (let [send       (if podcastindex
                     (podcastindex/sender podcastindex {:send client/send!})
                     client/send!)
        fetch      (proxy/handler {:user-agent client/user-agent :send send})
        proxy      (at-most 4 30 busy-proxy
                            (fn [request]
                              (timing/timed "upstream" #(fetch request))))
        ;; no at-most, which would hold up the cached thumbnails too, since
        ;; the handler limits its own jobs
        thumbnails (artwork/handler {:cache-dir artwork-dir})
        dav        (cond
                     (nil? sync-dir) nil
                     listener-header (sync-folders sync-dir listener-header)
                     :else           (webdav-server/handler (folder/store sync-dir) "/dav/"))
        gpodder    (when devices
                     (device/gpodder-handler
                      devices
                      (if listener-header
                        #(:folder (listener % listener-header))
                        (constantly ""))))]
    (cond-> #{["/proxy" :any proxy :route-name ::proxy]
              ["/artwork" :any thumbnails :route-name ::artwork]
              ["/api/server" :get (server-info podcastindex sync-dir listener-header
                                               devices)
               :route-name ::server-info]}
      dav     (conj ["/dav" :any dav :route-name ::sync-folder]
                    ["/dav/*path" :any dav :route-name ::sync-document])
      gpodder (conj ["/api/2/*path" :any gpodder :route-name ::gpodder]))))

(defn connector
  "A Jetty connector of the server with the `settings` below, not yet
  started.

  - :port, the port to listen on
  - :host, the address to listen on, or nil for localhost
  - :names, the names that it answers to besides localhost, e.g. the
    machine's name on a tailnet
  - :client-dir, the folder of the app's files
  - :release?, whether they're a release build, which needs no eval
  - :podcastindex, the credentials of the Podcast Index, or nil
  - :artwork-dir, the folder of the thumbnails of artwork, or nil to keep
    none
  - :sync-dir, the folder that the listener's devices sync through, or nil
    to offer no sync
  - :listener-header, the header in which a proxy in front names the
    listener, in lower case, or nil for one listener
  - :devices, the registry of the server's own devices, from
    server.device/registry, or nil for a server that's no device"
  [{:keys [host port names client-dir release? podcastindex artwork-dir sync-dir
           listener-header devices]
    :as   settings}]
  (let [policy {:object-src "'none'"
                :script-src (if release? "'self'" "'self' 'unsafe-eval'")}]
    (-> (conn/default-connector-map (or host "localhost") port)
        (conn/with-interceptors
          [errors
           interceptors/not-found
           ;; scripts from this server only, with eval for shadow-cljs's
           ;; development builds; images, media and the rest from any host;
           ;; no HSTS on plain HTTP
           (secure-headers/secure-headers
            {:content-security-policy-settings policy
             :hsts-settings                    nil})
           (known-names names)
           no-funnel
           same-origin-writes
           (index-fallback client-dir)
           folders])
        (conn/with-routes (routes podcastindex artwork-dir sync-dir listener-header
                                  devices)
                          (client-routes client-dir))
        (jetty/create-connector {:exception-analyzer reported}))))

(defonce ^{:doc "The running server, or nil when stopped: a map of its
  :connector and of :steps, the executor that steps its devices, which is
  nil for a server that's no device."}
  server
  (atom nil))

;; The server believes the header that names the listener, and anyone who
;; reaches its port can send one. Tailscale Serve removes the header from
;; a request that already has it, so the header is true only for requests
;; that come through the proxy. A second route to the port, e.g. one that
;; a container publishes, would let a client name any listener.
;; https://tailscale.com/kb/1312/serve#identity-headers
;;
;; Without the header, the sync folder itself is everyone's. If it
;; already holds a folder for each listener, a server that lost its
;; setting would merge their libraries there.
(defn refusal
  "The reason why the server doesn't start with the `opts` of start!, as a
  sentence, or nil if it starts."
  [{:keys [host sync-dir listener-header proxy-only?] :as opts}]
  (cond
    (and listener-header
         (not proxy-only?)
         (not (contains? #{nil "localhost" "127.0.0.1" "::1"} host)))
    (str "The server names each listener by the header " listener-header
         ", which anyone who reaches its port can send. Listen on localhost "
         "behind the proxy, or set ELEKTROLYT_PROXY_ONLY=true where nothing "
         "but the proxy reaches the port.")

    ;; a listener's folder is never hidden (see listener-folder), where a
    ;; sync client's folder of old versions can be
    (and sync-dir
         (not listener-header)
         (some #(str/ends-with? (.getName ^java.io.File %) ".edn")
               (mapcat #(.listFiles ^java.io.File %)
                       (remove #(str/starts-with? (.getName ^java.io.File %) ".")
                               (.listFiles (io/file sync-dir))))))
    (str "The sync folder " sync-dir " holds a folder for each listener, "
         "and no header names them, so they'd all sync through one folder. "
         "Set ELEKTROLYT_LISTENER_HEADER again.")))

(defn start!
  "Start the server with the `opts` below, unless it's running. It throws
  where refusal has a reason not to start.

  - :port, 8400 by default
  - :host, the address to listen on, localhost by default. The server has
    no login, so pass another only where nothing but your own network can
    reach it, e.g. in a container whose port isn't published
  - :names, the names that it answers to besides localhost, none by
    default
  - :client-dir, the folder of the app's files, public/ by default
  - :release?, whether they're a release build, false by default
  - :secrets, an EDN file with the Podcast Index's credentials under
    :podcastindex, by default the file that PODCAST_APP_SECRETS names, if
    any
  - :artwork-dir, the folder of the thumbnails of artwork, .cache/artwork
    by default
  - :sync-dir, the folder that the listener's devices sync through, none
    by default
  - :listener-header, the header in which a proxy in front of the server
    names the listener, e.g. \"tailscale-user-login\" behind Tailscale
    Serve. Each listener then gets a sync folder of their own. Pass it
    only where every request comes through that proxy, since anyone else
    could send the header themselves
  - :proxy-only?, true to say that nothing but that proxy reaches the
    port, which a server with a :listener-header needs on any :host but
    localhost
  - :device?, whether the server syncs as a device of the listener, which
    keeps their feeds current and serves the gpodder API for other
    podcast apps, false by default. It needs a :sync-dir
  - :device-dir, the folder where that device saves its feeds,
    .cache/device by default"
  ([]
   (start! {}))
  ([{:keys [host port names client-dir release? secrets artwork-dir sync-dir
            listener-header device? device-dir]
     :or   {port        8400
            client-dir  "public"
            secrets     (System/getenv "PODCAST_APP_SECRETS")
            artwork-dir ".cache/artwork"
            device-dir  ".cache/device"}
     :as   opts}]
   (when-let [reason (refusal opts)]
     (throw (ex-info reason (select-keys opts [:host :sync-dir :listener-header]))))
   (when-not @server
     (let [podcastindex    (podcastindex-credentials secrets)
           listener-header (some-> listener-header str/lower-case)
           devices         (when (and sync-dir device?)
                             (device/registry sync-dir device-dir))]
       (reset! server
               {:connector (conn/start! (connector {:host            host
                                                    :port            port
                                                    :names           names
                                                    :client-dir      client-dir
                                                    :release?        release?
                                                    :podcastindex    podcastindex
                                                    :artwork-dir     artwork-dir
                                                    :sync-dir        sync-dir
                                                    :listener-header listener-header
                                                    :devices         devices}))
                :steps     (some-> devices (device/start! (some? listener-header)))})
       (tel/log! {:level :info :id :server/started
                  :data  {:port            port
                          :names           names
                          :release?        (boolean release?)
                          :podcastindex?   (some? podcastindex)
                          :sync-folder?    (some? sync-dir)
                          :listener-header listener-header
                          :device?         (some? devices)}}
                 (str "The app is on http://localhost:" port "/"
                      (when release? ", as a release build")
                      (when podcastindex ", with the Podcast Index")
                      (when sync-dir ", with a sync folder")
                      (when (and sync-dir listener-header) " for each listener")
                      (when devices ", as a device of its own")))))
   @server))

(defn stop!
  "Stop the server."
  []
  (when-let [{:keys [connector steps]} @server]
    (some-> steps device/stop!)
    (conn/stop! connector)
    (reset! server nil)))

(defn settings
  "The options that start! takes for a listener's own server, read from
  `env`, a map of the environment's variables. With them, the server
  serves a release of the app from target/release and keeps a sync folder
  in .cache/sync.

  - ELEKTROLYT_NAMES, the names that the server answers to besides
    localhost, separated by commas, e.g. the machine's name on a tailnet
  - ELEKTROLYT_PORT, its port, 8400 by default
  - ELEKTROLYT_HOST, the address that it listens on, localhost by default
  - ELEKTROLYT_LISTENER_HEADER, the header in which a proxy in front
    names the listener, e.g. Tailscale-User-Login, so that each listener
    gets a sync folder
  - ELEKTROLYT_PROXY_ONLY, true to say that nothing but that proxy reaches
    the port, where the server listens on another address than localhost
  - ELEKTROLYT_DEVICE, true for a server that syncs as a device of the
    listener and serves the gpodder API, with its feeds in .cache/device"
  [env]
  (let [given  #(some-> (get env %) str/trim not-empty)
        host   (given "ELEKTROLYT_HOST")
        port   (given "ELEKTROLYT_PORT")
        header (given "ELEKTROLYT_LISTENER_HEADER")
        proxy  (given "ELEKTROLYT_PROXY_ONLY")
        device (given "ELEKTROLYT_DEVICE")]
    (when (and port (not (re-matches #"\d{1,5}" port)))
      (throw (ex-info "ELEKTROLYT_PORT is not a port number" {:port port})))
    (cond-> {:client-dir "target/release"
             :release?   true
             :sync-dir   ".cache/sync"
             :names      (into #{}
                               (comp (map str/trim) (remove str/blank?))
                               (some-> (given "ELEKTROLYT_NAMES") (str/split #",")))}
      host              (assoc :host host)
      port              (assoc :port (parse-long port))
      header            (assoc :listener-header header)
      (= "true" proxy)  (assoc :proxy-only? true)
      (= "true" device) (assoc :device? true))))

(defn -main
  "Start the server from the command line with the settings in the
  environment's variables, e.g. on a home server:

      clojure -M:server -m dk.simongray.elektrolyt.server

  Build a release of the app with user/release! first."
  [& _]
  (let [{:keys [client-dir] :as opts} (settings (System/getenv))
        reason (if (.isFile (io/file client-dir "index.html"))
                 (refusal opts)
                 (str "There's no release of the app in " client-dir "/. "
                      "Build one with: clojure -M:cljs clj-run user/release!"))]
    (when reason
      (binding [*out* *err*]
        (println reason))
      (System/exit 1))
    (start! opts)))

(comment
  (start!)
  (stop!)
  (settings {"ELEKTROLYT_NAMES" "pi.example.ts.net"})
  #_.)
