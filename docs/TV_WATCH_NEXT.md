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
- Updates happen while the app runs: when the list settles in front, and at once when the app is left.
  Nothing is written during playback, and nothing wakes the TV or polls. A change made on another device
  shows after the app next opens.
- A card opens its title's Details with Home behind it. A card that belongs to another profile, account or
  server only opens the app.
- Provider rows carry the title, episode, progress, artwork and a random id. The launcher and other apps
  with the TV listings permission can read them, so profile ids, server addresses, title ids and tokens stay
  in the app's private `watch_next` preferences.
- Artwork is a public 16:9 image, or the poster when the title has none. An address that needs a session is
  left out.
- On-device mode publishes the local Continue Watching the same way.

`WatchNextPublisherTest`, `WatchNextDismissedTest` and `WatchNextTitleTest` run the row against a fake TV
provider. `HomeScreenTitleTest` covers opening a card. The provider hides the rows from a plain `adb shell`, so
read them as root on a disposable emulator whose image allows it (API 26 does, API 36 doesn't):

```sh
adb -s <serial> root
adb -s <serial> shell content query --uri content://android.media.tv/watch_next_program
```
