(ns ^:runtime dk.simongray.elektrolyt.runtime
  "The app's listeners, timers, locks and channels in a tab, gathered in
  one place since they reach outside the store."
  (:require [cljs.reader :as reader]
            [dk.simongray.play-nice.controls :as controls]
            [dk.simongray.play-nice.media :as media]
            [dk.simongray.play-nice.page.tabs :as tabs]
            [dk.simongray.play-nice.session :as session]
            [reitit.frontend.easy :as rfe]))

;; Timers

(defonce ^{:doc "The waiting timeouts and intervals by name, each a map of
  the browser's :id and whether it's an :interval?."}
  timers
  (atom {}))

(defn cancel!
  "Cancel the timer `k`, if it's waiting."
  [k]
  (when-let [{:keys [id interval?]} (get @timers k)]
    (if interval? (js/clearInterval id) (js/clearTimeout id))
    (swap! timers dissoc k)))

(defn later!
  "Call `f` in `ms` milliseconds as the timer `k`, replacing any timer of
  that name."
  [k ms f]
  (cancel! k)
  (let [id (js/setTimeout #(do (swap! timers dissoc k) (f)) ms)]
    (swap! timers assoc k {:id id})))

;; Network Information API: saveData is the listener's wish for less data,
;; e.g. in a browser's data saver
;; https://developer.mozilla.org/en-US/docs/Web/API/NetworkInformation/saveData
(defn prefetch-soon!
  "Call `f` in `ms` milliseconds as the one prefetch that waits, in place
  of any other, unless the connection saves data (ui/prefetch.cljc)."
  [ms f]
  (when-not (some-> js/navigator .-connection .-saveData)
    (later! ::prefetch ms f)))

(defn prefetch-cancel!
  "Cancel the prefetch that waits, if any."
  []
  (cancel! ::prefetch))

(defn every!
  "Call `f` every `ms` milliseconds as the timer `k`, replacing any timer
  of that name, until it's cancelled."
  [k ms f]
  (cancel! k)
  (swap! timers assoc k {:id (js/setInterval f ms) :interval? true}))

(defn waiting?
  "Whether the timer `k` is waiting."
  [k]
  (contains? @timers k))

(defn soon!
  "Call `f` after the current task."
  [f]
  (js/setTimeout f 0))

(defn download!
  "Have the browser save the `text` as a file named `name`, of the media
  type `type`."
  [name text type]
  (let [url (js/URL.createObjectURL (js/Blob. #js [text] #js {:type type}))
        a   (js/document.createElement "a")]
    (set! (.-href a) url)
    (set! (.-download a) name)
    (.click a)
    (soon! #(js/URL.revokeObjectURL url))))

;; HTML Living Standard, the event loop's processing model: the browser
;; paints between tasks, right after the callbacks of requestAnimationFrame,
;; so a task queued from one runs once the frame is painted. A hidden page
;; gets no frames, so a timeout stands in for them.
;; https://html.spec.whatwg.org/multipage/webappapis.html#event-loop-processing-model
;; https://developer.mozilla.org/en-US/docs/Web/API/Window/requestAnimationFrame
;; https://web.dev/articles/optimize-long-tasks
(defn painted!
  "A promise that resolves once the browser has painted the page as it is,
  e.g. a button that changed when it was pressed, before a long task, or
  after the current task where nothing paints."
  []
  (js/Promise.
   (fn [resolve]
     (if (exists? js/requestAnimationFrame)
       (do (js/requestAnimationFrame #(soon! resolve))
           (js/setTimeout resolve 100))
       (soon! resolve)))))

;; Safari has requestIdleCallback only behind a setting, and there work
;; after the current task would run before the page paints what changed,
;; e.g. a feed encoded for the cache before the Show page's list shows
;; https://caniuse.com/requestidlecallback
(defn idle!
  "Call `f` once the page is idle, or after `ms` milliseconds at the
  latest, or once the page has painted in a browser without
  requestIdleCallback."
  [ms f]
  (if (exists? js/requestIdleCallback)
    (js/requestIdleCallback f #js {:timeout ms})
    (.then (painted!) (fn [_] (f)))))

;; Prioritized Task Scheduling, scheduler.yield(): the rest of a long piece
;; of work goes on ahead of other tasks, once the input that waits is
;; handled. Safari has no scheduler, so a message on a channel of its own
;; stands in, which waits behind the other tasks, but not for a timer's
;; clamp as setTimeout does.
;; https://developer.chrome.com/blog/use-scheduler-yield
;; https://developer.mozilla.org/en-US/docs/Web/API/Scheduler/yield
(defn yielded!
  "A promise that resolves once the browser has handled what waits, e.g.
  a click, between parts of a long piece of work."
  []
  (if (some-> js/globalThis .-scheduler .-yield)
    (.yield js/scheduler)
    (js/Promise.
     (fn [resolve]
       (let [channel (js/MessageChannel.)]
         (set! (.. channel -port1 -onmessage) (fn [_] (resolve)))
         (.postMessage (.-port2 channel) nil))))))

;; Channels

(defonce ^{:doc "The BroadcastChannels of the app by name, each opened at
  its first use."}
  channels
  (atom {}))

(defn channel
  "The BroadcastChannel `name`, opened at its first use, or nil in a
  browser without them."
  [name]
  (when (exists? js/BroadcastChannel)
    (or (get @channels name)
        (let [ch (js/BroadcastChannel. name)]
          (swap! channels assoc name ch)
          ch))))

(defn post!
  "Send the `message` to the other tabs on the channel `name`, as EDN."
  [name message]
  (some-> ^js (channel name) (.postMessage (pr-str message))))

(defn on-message!
  "Call `f` with each map that another tab sends as EDN on the channel
  `name`, ignoring anything else, e.g. a message from another version of
  the app."
  [name f]
  (some-> ^js (channel name)
          (.addEventListener "message"
                             (fn [^js e]
                               (let [message (try (reader/read-string (.-data e))
                                                  (catch :default _ nil))]
                                 (when (map? message)
                                   (f message)))))))

;; The page

;; Page Lifecycle API: the change to hidden is the last event that's sure
;; to fire, and the back/forward cache shows a page again without loading
;; it
;; https://developer.chrome.com/docs/web-platform/page-lifecycle-api
(defn on-hidden!
  "Call `f` whenever the page is hidden."
  [f]
  (.addEventListener js/document "visibilitychange"
                     #(when (= "hidden" js/document.visibilityState) (f))))

(defn on-visible!
  "Call `f` whenever the page is visible again."
  [f]
  (.addEventListener js/document "visibilitychange"
                     #(when (= "visible" js/document.visibilityState) (f))))

(defn visible?
  "Whether the page is visible now."
  []
  (= "visible" js/document.visibilityState))

(defn build
  "The build that this page runs, as a release marks it in the document
  (see server.release): a map of the :time of the build, an instant, and
  the :commit that it was built from, if known. It's nil for a page that
  isn't a release's, e.g. in development."
  []
  (let [mark #(some-> (js/document.querySelector (str "meta[name=\"" % "\"]"))
                      (.getAttribute "content"))
        time (some-> (mark "build-time") js/Date.)]
    (when (and time (not (js/isNaN (.getTime time))))
      (cond-> {:time time}
        (mark "build-commit") (assoc :commit (mark "build-commit"))))))

;; for a motion that CSS can't gate, e.g. a scroll that a script makes,
;; which would else smooth every scroll of its box
(defn motion?
  "Whether the listener allows motion, as prefers-reduced-motion says, and
  the page isn't shown for e-paper."
  []
  (and (.-matches (js/matchMedia "(prefers-reduced-motion: no-preference)"))
       (not= "paper" (.getAttribute js/document.documentElement "data-theme"))))

;; CSS View Transitions: the browser draws the page as it was, calls `f`,
;; and then moves to the page as it is. A transition that the next one
;; skips, e.g. at two quick changes of the Library's view, still calls its
;; `f`, but rejects its ready promise, which would else go unhandled.
;; https://developer.mozilla.org/en-US/docs/Web/API/Document/startViewTransition
;; https://drafts.csswg.org/css-view-transitions-1/#skip-the-view-transition
(defn transition!
  "Call `f`, which changes the page, in a view transition where the
  browser has them and the listener allows motion, or else at once."
  [f]
  (if (and (fn? (.-startViewTransition js/document)) (motion?))
    (doto (.startViewTransition js/document f)
      (-> .-ready (.catch (fn [_]))))
    (f)))

(defn on-pagehide!
  "Call `f` whenever the page unloads or goes into the back/forward
  cache."
  [f]
  (.addEventListener js/window "pagehide" (fn [_] (f))))

(defn on-pageshow!
  "Call `f` whenever the back/forward cache shows the page again."
  [f]
  (.addEventListener js/window "pageshow" #(when (.-persisted %) (f))))

(defn leaving
  "Ask the browser to confirm, with its own words, that the page goes, by
  the `event` of beforeunload."
  [^js event]
  (.preventDefault event)
  ;; for the browsers before Chrome 119
  (set! (.-returnValue event) true))

;; MDN, beforeunload: listen only while there's something to lose, since
;; Firefox keeps no page with the listener in its back/forward cache
;; https://developer.mozilla.org/en-US/docs/Web/API/Window/beforeunload_event
(defn warn-before-leaving!
  "Have the browser ask before the page goes, e.g. as its tab closes, when
  `on?`, and not otherwise."
  [on?]
  (if on?
    (.addEventListener js/window "beforeunload" leaving)
    (.removeEventListener js/window "beforeunload" leaving)))

(defn reload!
  "Load the page again. While changes aren't saved, the browser asks
  first, e.g. at the Reload of a newer version, since a reload loses
  them."
  []
  (.reload js/location))

(defn on-transitionend!
  "Call `f` with each element of the document whose CSS transition ends."
  [f]
  (.addEventListener js/document "transitionend" #(f (.-target %))))

(defn on-press!
  "Call `f` with true at each press of a pointer in the document, and with
  false at each press of a key."
  [f]
  (.addEventListener js/document "pointerdown" (fn [_] (f true)) true)
  (.addEventListener js/document "keydown" (fn [_] (f false)) true))

(defn on-change!
  "Call `f` with each element of the document whose value the listener
  changes."
  [f]
  (.addEventListener js/document "change" #(f (.-target %))))

(defn follow-history!
  "Follow the window's history with the reitit `router` and `opts`,
  calling `on-navigate` with each match, the current one first."
  [router on-navigate opts]
  (rfe/start! router on-navigate opts))

;; Before the router starts, a link of the frame would load the page again
;; and start the wait over
(defn hold-links!
  "Until `routed?` gives true, keep a plain click on a link of the
  navigation from loading its page: push its path to the history instead,
  unless it's the page's own (elektrolyt.cljs), and call `f` with the
  path, e.g. to render the frame there."
  [routed? f]
  (letfn [(held [^js e]
            (if (routed?)
              (.removeEventListener js/document "click" held)
              (when-let [^js a (some-> ^js (.-target e) (.closest "nav a[href]"))]
                (when-not (or (pos? (.-button e)) (.-metaKey e) (.-ctrlKey e)
                              (.-shiftKey e) (.-altKey e))
                  (.preventDefault e)
                  (when-not (= js/location.href (.-href a))
                    (.pushState js/history nil "" (.-href a)))
                  (f (.-pathname a))))))]
    (.addEventListener js/document "click" held)))

(defn swallow-click!
  "Keep the click that follows the release of a press from reaching the
  page, e.g. from opening the menu of the grip that a drag began on."
  []
  (let [swallow #(doto ^js % .stopPropagation .preventDefault)]
    (.addEventListener js/window "click" swallow #js {:capture true :once true})
    (js/setTimeout #(.removeEventListener js/window "click" swallow true) 0)))

;; A menu closes at a press anywhere else, as the platform's own do, which
;; the focus can't tell: Safari doesn't focus a button that's pressed. The
;; press does nothing more, as at a native menu, e.g. on a button under
;; the dimmed page around a stack's fan, unless the browser takes it for a
;; scroll. A press inside, e.g. on the button that opened it, leaves it to
;; the button, and one after it closed some other way closes nothing more.
(defn dismiss-outside!
  "Call `f` at the next press outside the elements `ids`, e.g. those of a
  menu's button and list, to close it, and keep the press from clicking."
  [ids f]
  (letfn [(pressed [^js e]
            (when-not (some #(some-> (js/document.getElementById %) (.contains (.-target e))) ids)
              (js/document.removeEventListener "pointerdown" pressed true)
              (f)
              (js/window.addEventListener "pointerup" released true)
              (js/window.addEventListener "pointercancel" released true)))
          (released [^js e]
            (js/window.removeEventListener "pointerup" released true)
            (js/window.removeEventListener "pointercancel" released true)
            (when (= "pointerup" (.-type e))
              (swallow-click!)))]
    (js/document.addEventListener "pointerdown" pressed true)))

;; Pointer events, so that a mouse, a pen and a finger press alike. The
;; element captures the pointer, so that its moves reach it wherever the
;; pointer goes, and Escape is heard in the capture phase, before the
;; page's own handlers.
;; https://developer.mozilla.org/en-US/docs/Web/API/Pointer_events
(defn follow-press!
  "Follow the press of the pointer in the pointerdown `event` until it's
  let go: call `moved` with each pointermove, `escaped` with each keydown
  of Escape, and `ended` with whether the pointer was released, rather
  than cancelled, e.g. by a scroll."
  [^js event moved escaped ended]
  (let [^js element (.-currentTarget event)]
    (letfn [(escape [^js e]
              (when (= "Escape" (.-key e))
                (escaped e)))
            (released [_] (end true))
            (cancelled [_] (end false))
            (end [released?]
              (.removeEventListener element "pointermove" moved)
              (.removeEventListener element "pointerup" released)
              (.removeEventListener element "pointercancel" cancelled)
              (.removeEventListener js/window "keydown" escape true)
              (ended released?))]
      (.setPointerCapture element (.-pointerId event))
      (.addEventListener element "pointermove" moved)
      (.addEventListener element "pointerup" released)
      (.addEventListener element "pointercancel" cancelled)
      (.addEventListener js/window "keydown" escape true))))

(defonce ^{:doc "The scroll position of the main content as each history
  entry was left, by the entry's key."}
  scroll-positions
  (atom {}))

;; HTML, the Navigation API: navigate fires at a push, a replace or a
;; traversal before the URL changes, while currentEntry is still the entry
;; that's left. The browser's own restore of an inner scroller comes during
;; a traversal, while the page that's left is still rendered, so the app
;; keeps the positions itself. Without the API, e.g. in Safari before 26.2,
;; Back goes to the top.
;; https://html.spec.whatwg.org/multipage/nav-history-apis.html#navigation-api
(defn keep-scroll-positions!
  "Keep the scroll position of the element `id` for each history entry as
  it's left, where the browser has the Navigation API."
  [id]
  (when-let [^js navigation (.-navigation js/globalThis)]
    (.addEventListener navigation "navigate"
                       (fn [_]
                         (when-let [element (js/document.getElementById id)]
                           (swap! scroll-positions assoc
                                  (.. navigation -currentEntry -key)
                                  (.-scrollTop element)))))))

(defn scroll-position
  "The scroll position kept for the current history entry, or nil."
  []
  (when-let [k (some-> js/globalThis .-navigation .-currentEntry .-key)]
    (get @scroll-positions k)))

;; CSS Scroll Anchoring keeps what's in view in place as content goes in
;; above it, but on a Show page Firefox anchored to something else, so the
;; app keeps the rows in place itself. A scroll by script drops the
;; browser's own anchor, so the two never add up.
;; https://drafts.csswg.org/css-scroll-anchoring/
(defn kept-in-place!
  "Call `f`, which renders a change of the page, and keep the first of the
  elements in main that `selector` names whose top is in view where it
  was, once main has scrolled."
  [selector f]
  (let [main   (js/document.getElementById "main")
        top    (some-> main .getBoundingClientRect .-top)
        el     (when (some-> main .-scrollTop pos?)
                 (some #(when (<= top (.-top (.getBoundingClientRect %))) %)
                       (array-seq (.querySelectorAll main selector))))
        before (some-> el .getBoundingClientRect .-top)]
    (f)
    (when (some-> el .-isConnected)
      (let [moved (- (.-top (.getBoundingClientRect el)) before)]
        (when-not (zero? moved)
          (set! (.-scrollTop main) (+ (.-scrollTop main) moved)))))))

(defn watch!
  "Call `f` with the old and the new state at each change of the atom
  `store`, as the watch `k`."
  [store k f]
  (add-watch store k (fn [_ _ old new] (f old new))))

(defn unwatch!
  "Stop the watch `k` of the atom `store`."
  [store k]
  (remove-watch store k))

;; The player

(defonce ^{:doc "The function that stops following the player's audio
  element, or nil."}
  detach
  (atom nil))

(defn detach-player!
  "Stop following the player's audio element and clear the lock screen's
  buttons."
  []
  (when-let [f @detach]
    (reset! detach nil)
    (f)))

(defn attach-player!
  "Follow the player's audio `element` with play-nice, in place of any
  element before it: report its media state, put it on the lock screen,
  pause it when another tab takes the play lock, and follow the keys
  pressed in the player. It takes these options:

  - :on-media and :on-report, functions called with the element's media
    state at each of its events
  - :lock, the name of the play lock across the tabs
  - :keys-element, the element whose keys control the player, and
    :handlers, the functions of the keys' actions"
  [element {:keys [on-media on-report lock keys-element handlers]}]
  (detach-player!)
  (let [events {:events (conj media/events :timeupdate)}]
    (reset! detach
            (juxt (media/watch! element on-media events)
                  (media/watch! element on-report events)
                  (session/attach! element)
                  ;; clears the buttons that lock-screen! set, since
                  ;; session/attach! clears only the :actions it's given
                  #(session/actions! {})
                  (tabs/attach! element lock)
                  (controls/listen! keys-element element handlers)))))

(defn lock-screen!
  "Show the episode's `metadata` on the lock screen, with `actions` as the
  handlers of its buttons."
  [metadata actions]
  (session/metadata! metadata)
  (session/actions! actions))

;; An audio element fetches its file in no-cors mode with credentials, and
;; Chromium keeps the connections of requests with and without them apart,
;; so the HEAD goes the same way: Fetch lets a HEAD cross origins in
;; no-cors mode, and it follows the redirects as the element does. The
;; IAB's guidelines count no HEAD as a download, since it transfers no data
;; (PTMG v2.3, 5.5.2), and the URL is the enclosure's as published, as
;; Flightcast asks of players.
;; https://fetch.spec.whatwg.org/#cors-safelisted-method
;; https://chromium.googlesource.com/chromium/src/+/main/net/socket/client_socket_pool.cc
;; https://github.com/IABTechLab/Podcast-Technical-Measurement/blob/main/PTM-Guidelines_v2.3.md
;; https://flightcast.com/player-recommendations
(defn warm-chain!
  "Send a HEAD request to the `url` of a media file, following its
  redirects, so that the connections along them are open when the player
  fetches the file. A failure is ignored."
  [url]
  (-> (js/fetch url #js {:method      "HEAD"
                         :mode        "no-cors"
                         :credentials "include"
                         :cache       "no-store"
                         :priority    "low"})
      (.catch (constantly nil)))
  nil)
