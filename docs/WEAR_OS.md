# Wear OS companion (Galaxy Watch)

Say what you ate on the watch, check the estimate, tap Save. Works with Wear OS 3
and newer (Galaxy Watch4 onward); Tizen watches cannot run it.

The watch only captures speech and shows results. The phone keeps the AI key, runs
the analysis and writes the diary, so AI must already be set up in the phone app.

## Build

Off by default: the watch-phone link needs Google Play Services, which the F-Droid
build must not contain. `-Pwear=true` adds the link to the phone app and enables
the `:wear` module.

```bash
cd android
./gradlew -Pwear=true :app:assembleDebug :wear:assembleDebug
```

- Phone: `app/build/outputs/apk/debug/app-arm64-v8a-debug.apk`
- Watch: `wear/build/outputs/apk/debug/wear-debug.apk`

Both must have the same package name **and signing key** or they cannot see each
other. Build both on one machine, and do not mix debug with release, or a
self-built watch app with the F-Droid or Codeberg phone app.

## Install

1. Phone: `adb install -r <phone apk>`
2. Watch: enable Developer options (Settings > About watch > Software information,
   tap Software version 7 times), then turn on ADB debugging and Wireless debugging.
3. Choose "Pair new device" on the watch, then `adb pair <ip:port>` with the code
   shown, `adb connect <ip:port>` with the port on the main Wireless debugging
   screen, and `adb -s <ip:port> install -r <watch apk>`.
4. Optional: add the "Log food" tile, or assign Chompass to a watch button.

## How it works

| Step | Where | Code |
|------|-------|------|
| Speech to text | Watch system recognizer | `wear/.../WearActivity.kt` |
| Request, then background analysis | Phone | `app/src/wearLink/.../PhoneWearService.kt` |
| Save on confirmation | Phone | `app/src/wearLink/.../WearFoodLogger.kt` |
| Message format (compiled into both) | Shared | `wear/src/shared/.../WearProtocol.kt` |

Every request enters the phone's analysis queue before the AI call. If the AI fails
or the watch goes out of range, the text is still there to run or log later.
Discarded estimates stay in the queue history for 7 days.

Tests: `./gradlew -Pwear=true :app:testDebugUnitTest --tests 'app.chompass.wear.*'`

## Privacy

Speech is transcribed by the watch's speech service (normally Google), and the text
travels to the phone through Google Play Services. After that it follows the same
path as text typed into the phone app.

## F-Droid

F-Droid's scanner reads every Gradle file in the repo, so `android/wear` may need a
`scandelete` entry in the metadata (as `web` has) before a release includes it.
