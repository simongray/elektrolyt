(ns dk.simongray.elektrolyt.ui.artwork
  "The artwork of a show or an episode as an img, in the sizes that its
  feed names or else in the server's thumbnails of it."
  (:require [clojure.string :as str]
            [dk.simongray.elektrolyt.ui.memo :as memo]
            [dk.simongray.wary-fetch.url :as url]))

(def thumbnails-path
  "The path of the server's thumbnails of artwork."
  "/artwork")

;; A few fixed widths, as Pocket Casts has 200, 480 and 960 and Next.js
;; allows only the widths in its config, since each width that a stranger
;; asks for would be another file in the server's cache
;; https://github.com/Automattic/pocket-casts-android/blob/cedff55/modules/services/repositories/src/main/java/au/com/shiftyjelly/pocketcasts/repositories/images/PodcastImage.kt
;; https://nextjs.org/docs/app/api-reference/components/image#imagesizes
(def widths
  "The widths of the thumbnails in pixels, for rows of 48 to 64 CSS pixels,
  artwork of 256 at twice the density, and a show's cover across a phone's
  screen. Each is half the next, so that scaling down by halves passes
  through each one."
  [64 128 256 512 1024])

(defn thumbnail-url
  "The URL of the thumbnail of the artwork at `url` that's `width` pixels
  wide, from the server's handler at `path`."
  [path url width]
  (str path "?url=" (url/percent-encode url) "&w=" width))

(def thumbnails
  "The server's thumbnails of the artwork at `url`, as maps of :href and
  :width, or nil for a URL that isn't http or https, e.g. a data URL.

  The server doesn't scale artwork up, so a thumbnail can be narrower than
  its :width. Each row with artwork asks at every render, so they're kept
  for the last 2,000 URLs."
  (memo/remember-each
   (fn [url]
     (when (url/web-url? url)
       (mapv #(hash-map :href (thumbnail-url thumbnails-path url %) :width %)
             widths)))))

;; Most feeds name a single artwork of 3000 pixels and no smaller sizes,
;; e.g. 1.4 MB for each episode of an Anchor feed
(defn sizes
  "The sizes of the artwork of `x`: the :artwork-sizes that its feed names,
  or else the server's thumbnails, or nil for artwork that the server
  can't fetch."
  [{:keys [artwork artwork-sizes] :as x}]
  (or (not-empty artwork-sizes)
      (thumbnails artwork)))

(defn smallest
  "The href of the smallest size of the artwork of `x` that's at least
  `width` pixels wide, or else its :artwork, or nil without artwork."
  [x width]
  (or (->> (sizes x)
           (filter #(<= width (:width %)))
           (sort-by :width)
           first
           :href)
      (:artwork x)))

(defn srcset
  "The srcset of the artwork `sizes`, maps of an :href and a :width."
  [sizes]
  (str/join ", " (map #(str (:href %) " " (:width %) "w") sizes)))

;; The unit follows the window (tokens.css), and a length in a sizes
;; attribute can't follow the root's size, so the width in each class of
;; window is spelled out
(defn by-unit
  "The sizes attribute of artwork that's `size` CSS pixels wide where the
  unit is 16, with its width in each class of window."
  [size]
  (str "(min-width: 120em) " (Math/round (* size 1.25)) "px, "
       "(min-width: 50em) " (Math/round (* size 1.125)) "px, "
       "(min-width: 37.5em) " (Math/round (* size 1.0625)) "px, "
       size "px"))

;; The artwork heads the Details column once the main content is 48 rem
;; wide, in a window about 74 em wide with the rail and the gutters. Rem
;; follows the reader's font size, as the layout does.
(def intro-sizes
  "The sizes attribute of the artwork in the header of an episode, at the
  head of the Details column or else beside the title."
  "(min-width: 120em) 20rem, (min-width: 74em) 18rem, (min-width: 50em) 11.25rem, (min-width: 37.5em) 10.625rem, 7.5rem")

(def cover-sizes
  "The sizes attribute of the artwork in the header of a show, which is a
  cover across the page on a phone, between the gutters of 4vw each."
  "(min-width: 120em) 20rem, (min-width: 74em) 18rem, (min-width: 50em) 11.25rem, (min-width: 37.5em) 10.625rem, 92vw")

;; CSS Wizardry, the ultimate LQIP technique: a small copy that's likely in
;; the cache, e.g. the one that a row of 48 or a search result of 64 pixels
;; loaded at the screen's density, fills the box at once, and the large
;; artwork covers it once it arrives
;; https://csswizardry.com/2023/09/the-ultimate-lqip-lcp-technique/
(defn under
  "The style that shows a small copy of the artwork of `x` under its img
  while the img loads, or nil for artwork without small sizes."
  [x]
  (when (seq (sizes x))
    {:background-image (str "image-set(url(\"" (smallest x 64) "\") 1x, url(\""
                            (smallest x 128) "\") 2x)")
     :background-size  "cover"}))

;; HTML, section 4.8.4.3: with widths in the srcset and the img's size in
;; sizes, a browser loads the smallest artwork that fills it at the
;; screen's density. W3C, Images tutorial, decorative images: the title
;; beside the artwork names the show, so the alt is empty.
(defn img
  "The img of the artwork of `x`, a show or an episode, `size` CSS pixels
  square where the unit is 16, with the `attrs` merged in, or nil without
  artwork. With :under in the `attrs`, a small copy lies under it while it
  loads."
  [{:keys [artwork] :as x} size attrs]
  (when artwork
    (let [candidates (sizes x)]
      [:img (merge {:src      artwork
                    :alt      ""
                    :width    size
                    :height   size
                    :decoding "async"}
                   (when (seq candidates)
                     {:srcset (srcset candidates)
                      :sizes  (by-unit size)})
                   (cond-> (dissoc attrs :under)
                     (:under attrs) (update :style merge (under x))))])))

;; Over HTTP/1.1, a browser opens about six connections to a server, and
;; each thumbnail that the server has yet to make holds one for a while. A
;; page's rows of artwork took them all, and the request for the page's
;; own data waited behind them. On a Show page that's the whole feed,
;; which a subscription needs.
;; https://developer.mozilla.org/en-US/docs/Web/HTTP/Guides/Connection_management_in_HTTP_1.x
;;
;; TODO: any other request to the server, e.g. a sync, can still wait
;; behind thumbnails that the server has yet to make. Either the page
;; keeps only a few thumbnails in flight, like its colours, or the server
;; goes behind HTTPS, since HTTP/2 has no such limit.
(def blank
  "A transparent image of one pixel as a data URL, which costs no request."
  "data:image/gif;base64,R0lGODlhAQABAAAAACH5BAEKAAEALAAAAAABAAEAAAICTAEAOw==")

(defn held
  "The `img` of some artwork with the blank image in place of the artwork,
  so that the browser doesn't fetch it while the page waits for its own
  data, or nil without an img. It keeps its size and what's behind it."
  [img]
  (some-> img (update 1 #(-> (dissoc % :srcset :sizes) (assoc :src blank)))))

;; WCAG 2.2, technique H2: an image and the text beside it that link to
;; the same page are one link, not two in turn. The title is that link, so
;; the artwork's link is for a pointer alone, out of the tab order and
;; hidden from a screen reader.
;; https://www.w3.org/WAI/WCAG22/Techniques/html/H2
(defn linked
  "The artwork `img` as a link to `href`, with the `title` beside it as its
  tooltip and the `attrs` merged in, or nil without an img."
  ([href title img]
   (linked href title img nil))
  ([href title img attrs]
   (when img
     [:a.artwork-link (merge {:href href :title title :tabindex -1 :aria-hidden "true"} attrs)
      img])))
