Quickly vibe coded App that lets you set a Discord Webhook URL and checks if your phone is in Do Not Disturb mode. If it is, it's gonna forward all non-silent notifications that aren't on the exclusion list (you can choose which Apps are added to it) to that Webhook. It skips relaying while Digital Wellbeing's Bedtime mode is active, since Bedtime mode turns on Do Not Disturb on its own. On GrapheneOS/AOSP (no Digital Wellbeing), it instead detects when DND was turned on by an automatic rule such as the "Sleeping" schedule rather than the manual DND toggle. I made it so it doesn't show in App Drawer, so you need to open it with adb:

```
adb shell am start -n dev.notificationrelay/.MainActivity
```

And from there also grant it access to read notifications.

While the phone is plugged in with USB debugging connected (the system's "USB debugging connected" notification), it logs matching notifications to logcat (`NotificationRelay`, prefix `NOTIFY <json>` / `DISMISS <json>`) instead of posting to Discord, and relays them regardless of DND, Bedtime mode or automatic DND rules. If you have phone-notifications script from releases running, it will try to intercept those and post them to notify-send thingy.
I just made it so I can see notifications on Discord on my Laptop when in school since my teach gets angry when I pull out my phone.
