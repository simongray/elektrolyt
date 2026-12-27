// What the page needs before anything renders. A file of its own, since
// the server's Content-Security-Policy allows no inline script.

// The colours and the contrast that the listener chose, from the copies
// that themed! in ui/document.cljs keeps in localStorage, rather than the
// device's until the library is restored.
try {
  const theme = localStorage.getItem("dk.simongray.elektrolyt.theme");
  if (theme === "light" || theme === "dark" || theme === "paper") {
    document.documentElement.dataset.theme = theme;
  }
  const contrast = localStorage.getItem("dk.simongray.elektrolyt.contrast");
  if (contrast === "standard" || contrast === "more") {
    document.documentElement.dataset.contrast = contrast;
  }
} catch (e) {
  // no storage, e.g. in a private window: the device's colours, until then
}

// Whether the page runs as an app from an iPhone's Home Screen, which only
// Safari's navigator.standalone says of a site without a manifest: its
// display mode is the browser's there (iOS 26.3). The layout leaves room
// under the status bar for it (layout.css).
if (navigator.standalone) {
  document.documentElement.dataset.standalone = "";
}
