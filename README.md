Quickly vibe coded App that lets you set a Discord Webhook URL and checks if your phone is in Do Not Disturb mode. If it is, it's gonna forward all non-silent notifications that aren't on the exclusion list (you can choose which Apps are added to it) to that Webhook. I made it so it doesn't show in App Drawer, so you need to open it with adb:

```
adb shell am start -n dev.notificationrelay/.MainActivity
```

And from there also grant it access to read notifications.

While the phone is plugged in with USB debugging connected (the system's "USB debugging connected" notification — also when scrcpy is mirroring the screen to the computer), it logs matching notifications to logcat (`NotificationRelay`, prefix `NOTIFY <json>` / `DISMISS <json>`) instead of posting to Discord. `~/.local/bin/phone-notifications` tails those over adb, shows them as desktop notifications via `notify-send` (quickshell), and closes the desktop notification when it disappears from the phone.
I just made it so I can see notifications on Discord on my Laptop when in school since my teach gets angry when I pull out my phone.
