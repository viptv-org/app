# Android TV: Continue Watching on the home screen

On an Android TV or Google TV device the app mirrors the active profile's Continue Watching into the
launcher's Watch Next row (`org.viptv.app.watchnext`, `androidx.tvprovider`). Phones, tablets, Fire TV,
desktop and web write nothing.

| The card | When |
|---|---|
| appears | a title is in Continue Watching as in progress, or its next episode is ready to watch |
| changes | playback stops, the next episode takes over, or the order changes; only changed rows are written |
| disappears | the title is finished, marked watched or removed from Continue Watching |
| all disappear at once | profile switch, sign-out, expired session, removed profile, another account or server, on-device mode |
| stays away | the viewer removed it on the home screen, until the title is watched again |

- The row holds at most 12 titles, one card per title, in the app's order.
- Kids profiles, PIN-locked profiles and profiles whose restrictions the app can't read publish nothing.
- While the app runs, the row is updated when the list settles in front, and at once when the app is left.
  Nothing is written during playback.
- A card opens its title's Details with Home behind it. A card that belongs to another profile, account or
  server only opens the app.
- Provider rows carry the title, episode, progress, artwork and a random id. The launcher and other apps
  with the TV listings permission can read them, so profile ids, server addresses, title ids and tokens stay
  in the app's private `watch_next` preferences.
- Artwork is a public 16:9 image, or the poster when the title has none. An address that needs a session is
  left out.
- On-device mode publishes the local Continue Watching the same way.

## While the app is closed

`WatchNextJobService` asks the server every 6 hours, when the TV is online, whether the row is still right
(`POST /api/v4/home-screen`). A change made on another device shows after the next check, or when the app opens.

| The server | The row |
|---|---|
| says nothing moved | stays |
| sends titles | shows them, by the rules above |
| says clear (kids profile, deleted or switched profile), or refuses the saved sign-in twice | is removed at once, until the app publishes it again |
| can't be reached, or fails | stays for 24 hours after the last answer, then is removed until the next answer |
| doesn't have the request (404, 405), or has never answered it | stays |

- The check reads the saved sign-in and never renews it: a job Android stops between a renewal and the save
  would sign the TV out. A refused token is read once more, because the open app may have just renewed it.
- A second job without a network condition removes the row after the 24 hours on a TV that stays offline.
- The jobs are scheduled again after an app update. They survive a restart of the TV where Android grants
  `RECEIVE_BOOT_COMPLETED`, which the manifest requests for Android TV only.
- With the app in front nothing is asked, and an answer that arrives after the app wrote the row is dropped.
- On-device mode has no server to ask and schedules nothing.

## Tests

`WatchNextPublisherTest`, `WatchNextCheckTest`, `WatchNextJobsTest`, `WatchNextDismissedTest` and
`WatchNextTitleTest` run the row against a fake TV provider. `HomeScreenTitleTest` covers opening a card. The
provider hides the rows from a plain `adb shell`, so read them as root on a disposable emulator whose image
allows it (API 26 does, API 36 doesn't). Job 4104 is the 6-hour check, 4105 the one that ends the row:

```sh
adb -s <serial> root
adb -s <serial> shell content query --uri content://android.media.tv/watch_next_program
adb -s <serial> shell cmd jobscheduler run -f <package> 4104
```
