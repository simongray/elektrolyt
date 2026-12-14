(ns dk.simongray.elektrolyt.library.played
  "Marking episodes played or unplayed, each change announced to a screen
  reader.

  Marking an episode played takes it out of the queue too, unless the player
  shows it. A mark can be undone until the next change here: unmarking an
  episode right after it was marked puts it back as it was, and marking
  several at once has a button for it. The state keeps the undo as
  :played-undo, a map of:

  - :episode, the episode whose page offers it
  - :label, what its button undoes, for a screen reader, when it has one
  - :ids, the episodes marked
  - :queue, the undo of taking them out of the queue, as library.queue has it
  - :inbox, those that were in the inbox

  An undo takes the mark off only the episodes that are still played, since
  another tab may have changed them in the meantime."
  (:require [dk.simongray.podcast.profile :as profile]
            [dk.simongray.podcast.profile.queue :as profile.queue]
            [dk.simongray.elektrolyt.library.changes :as changes]
            [dk.simongray.elektrolyt.library.inbox :as inbox]
            [dk.simongray.elektrolyt.library.queue :as queue]
            [dk.simongray.elektrolyt.ui.text :as text]))

;; Apple's Mark as Played takes an episode off Up Next, and AntennaPod's
;; listeners ask for the same, since finishing an episode does it too.
;; https://ios.gadgethacks.com/how-to/mark-episodes-as-played-apple-podcasts-remove-them-from-your-up-next-queue-0199670/
;; https://forum.antennapod.org/t/toggling-played-state-optionally-resets-progress-and-removes-from-queue/2982
(defn leaving-queue
  "Those of the episodes `ids` that marking them played takes out of the
  queue in `state`: all that are queued but the one the player shows."
  [{:keys [library] :as state} ids]
  (let [shown (:id (queue/current state))]
    (filterv #(and (profile.queue/queued? (:profile library) %) (not= shown %)) ids)))

(defn mark
  "The `profile` with the episodes `ids` played at `at`, and those of them
  in `leaving` out of the queue."
  [profile ids leaving at]
  (-> profile
      (profile/mark-all-played ids at)
      (profile.queue/dequeue-all leaving at)))

(defn undo
  "The undo of marking the episodes `ids` played on the page of the episode
  `id` in `state`, those in `leaving` out of the queue, with the `label`
  of its button, if it has one."
  [{:keys [library] :as state} id ids leaving label]
  {:episode id
   :label   label
   :ids     ids
   :queue   (queue/undo state leaving nil nil)
   :inbox   (filterv #(profile.queue/in-inbox? (:profile library) %) ids)})

(defn marked
  "The change of `state` that marks the episode `id` titled `title` played,
  which unmarking it right after takes back."
  [state id title]
  (let [leaving (leaving-queue state [id])]
    (changes/announced :played-undo
                       (str "Marked " title " played")
                       (undo state id [id] leaving nil)
                       [:played/mark [id] leaving])))

;; AntennaPod's listeners have asked for this since 2021, to catch up with a
;; show that they heard elsewhere.
;; https://forum.antennapod.org/t/the-ability-to-mark-episodes-older-than-selected-as-played/1449
(defn marked-up-to
  "The change of `state` that marks the episode `id` and those `earlier`
  played, which an undo takes back."
  [state id earlier]
  (let [ids     (conj (vec earlier) id)
        counted (text/counted (count ids) "episode")
        leaving (leaving-queue state ids)]
    (changes/announced :played-undo
                       (str "Marked " counted " played")
                       (undo state id ids leaving (str "marking " counted " played"))
                       [:played/mark ids leaving])))

(defn restorable
  "The ids of the `undo` that are still played in `profile`, in order."
  [profile {:keys [ids]}]
  (filterv #(profile/played? profile %) ids))

(defn offered
  "The undo in `state` on the page of the episode `id`, with only the :ids
  that it would take the mark off, or nil when it has none."
  [{:keys [library played-undo]} id]
  (when (= id (:episode played-undo))
    (when-let [ids (not-empty (restorable (:profile library) played-undo))]
      (assoc played-undo :ids ids))))

;; A box that's ticked by a slip is unticked at once, and that mustn't cost
;; the listener their place in the episode or in the queue.
(defn unmarked
  "The change of `state` that marks the episode `id` titled `title`
  unplayed.

  Right after the episode alone was marked played, it's the undo of that
  mark, which gives back where the episode was heard to and its place in
  the queue and the inbox. Otherwise it starts the episode over."
  [{:keys [played-undo] :as state} id title]
  (changes/announced :played-undo
                     (str "Marked " title " unplayed")
                     nil
                     (if (and (= [id] (:ids played-undo)) (offered state id))
                       [:played/restore played-undo]
                       [:played/unmark [id]])))

(defn restore
  "The `profile` with the marks of the `undo` taken off at `at`, and its
  episodes back in the inbox and the queue."
  [profile {:keys [inbox] queue-undo :queue :as undo} at]
  (-> profile
      (profile/unmark-all-played (restorable profile undo) at)
      (inbox/restore {:ids inbox} at)
      (queue/restore queue-undo at)))

(defn undone
  "The change of `state` that takes off the marks that its undo offers, or
  nil when there are none."
  [{:keys [played-undo] :as state}]
  (when-let [{:keys [ids] :as kept} (offered state (:episode played-undo))]
    (changes/announced :played-undo
                       (str "Marked " (text/counted (count ids) "episode") " unplayed")
                       nil
                       [:played/restore kept])))
