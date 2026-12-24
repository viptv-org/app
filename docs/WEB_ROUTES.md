# Web addresses

The web build gives every signed-in screen a path. `WebRoutes`
(`commonMain/.../state/WebRoutes.kt`) builds and parses them;
`WebRoutesTest` round-trips every route.

| Screen | Path |
|---|---|
| Home | `/` |
| Discover, Movies, Series, Anime | `/discover`, `/movies`, `/series`, `/anime`; on another list than the page's usual one `?type=…&catalog=…&addon=…&connection=…&genre=…&q=…&extras=…&values=…` (`type` on Discover only) |
| Live, Calendar, History, Downloads | `/live`, `/calendar`, `/history`, `/downloads` |
| My List, Continue watching | `/my-list`, `/continue-watching` |
| Search | `/search?q=<term>` |
| Settings | `/settings`, `/settings/<section>` (Sign out and Delete account open `/settings`) |
| Details, Sources | `/title/<kind>/<id>?provider=…&origin=…&connection=…&season=…` |
| Player | `/watch/<kind>/<id>?…`; opening it cold shows the title's Details |

- A cold load parses the address and opens it once the session has a
  profile (`openWebLocation`); until then sign-in and the profile picker
  keep the address. An unknown path or title opens Home.
- `BrowserBackHistory` pushes an entry when a forward step changes the
  path, replaces it otherwise (a typed search, a back step), and keeps
  the Back matrix rules (`BACK_MATRIX.md`). While a panel is open, Back
  closes it and the history returns to the entry it was on.
- Ctrl/Cmd-click and middle-click on a title card open its `/title` path
  in a new tab (`titleNewTabClick`).
- `/device`, `#ui-preview` and `#playback-qa` are routed by `Main.kt`
  before the app starts.
- The browser tab title follows the route: `VIPTV` for Home, `<screen> · VIPTV`
  for pages (`Search: <term> · VIPTV` while a search has text), and
  `<title name> · VIPTV` for Details and the player.
- The backend serves the app for any path whose last segment has no dot
  and isn't a 20+ character hex name; `WebRoutes` percent-escapes ids
  that would look like one.
- `tools/web_url_routes_smoke.py` checks deep links, reload,
  Back/Forward and new tabs in Chromium against a built distribution;
  `tools/web_back_smoke.py` checks Back and Escape over open panels.
