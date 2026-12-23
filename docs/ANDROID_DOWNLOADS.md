# Android downloads

`DownloadEngine` is the only implementation of the queue. On Android it transfers
only while it has a host; `DownloadHosting` picks the host and allows one at a time.
TV has no downloads.

| | API 26–33 | API 34 and later |
|---|---|---|
| Host | `DownloadService`, a `dataSync` foreground service | `DownloadJobService` as a user-initiated job (4103) |
| Only automatic downloads queued | The same service | An ordinary job (4102) |
| Waiting for a network, Wi-Fi or a retry | Job 4102 with that constraint or delay | Job 4103 stays scheduled with its network constraint; 4102 for a retry |
| Due while Android refuses the host in the background | Job 4102 transfers; the service takes over when the app is opened | Job 4102 transfers; job 4103 takes over when the app is opened |
| Stopped by the system | Item goes back to Queued with its bytes; job 4102 continues | Item goes back to Queued with its bytes; Android runs the job again |
| Stopped by the user in the task manager | Stays Queued until the app is opened (API 33) | Stays Queued until the app is opened |
| Reboot | Continues when the app is opened | Continues when the app is opened |

- A paused or empty queue has no job and no service.
- An item without a source link needs the open app to find one, so it asks for no host.
- `DownloadEngine.demand` is what the hosts follow: ready, waiting, due later or idle.
- Swiping the app out of recents doesn't stop downloads.

## Trying it on an emulator

```sh
adb -s <serial> shell cmd jobscheduler timeout org.viptv.experiment 4103   # stop by the system
adb -s <serial> shell cmd jobscheduler run -f org.viptv.experiment 4103    # run it again at once
adb -s <serial> shell cmd activity stop-app org.viptv.experiment           # task manager stop
```
