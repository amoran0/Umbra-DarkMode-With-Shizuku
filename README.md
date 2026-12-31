# Umbra

Dark mode for the Android apps that do not have one, and only for those. Umbra finds them and darkens them through [Shizuku](https://shizuku.rikka.app/), without root.

<p>
  <img src="docs/apps.png" width="270" alt="Umbra's list of apps without a dark theme, with the main switch above it">
  <img src="docs/choices.png" width="270" alt="The choices for one app: automatic, never, dark layer">
</p>

- **Finds the apps by itself.** It reads each app's theme, and looks at the first page if the theme does not tell.
- **Leaves the others alone.** An app with its own dark mode is never touched, unless you say so.
- **Keeps photos as they are.** Where Umbra draws the app itself, photos and videos keep their colours.
- **Per app.** Choose for each one how it behaves, or never to touch it.
- **Private.** Umbra has no internet permission. What it reads from the screen stays in memory.

The app is in English and Spanish.

## Install

You need Android 7 or later and [Shizuku](https://shizuku.rikka.app/). How well it works depends on the version, see [Android versions](#android-versions).

1. Install and start Shizuku. Without root it has to be started again after each reboot.
2. [Build Umbra](#build) and install it, then allow it in Shizuku.
3. Turn on **Force dark mode**. The phone itself must be in dark mode. If yours follows a schedule, Umbra's button keeps it and switches only until the next change.

There is also a Quick Settings tile. Before you uninstall Umbra on Android 17, turn it off: the setting belongs to the system and would stay on.

## Choices for each app

| Choice | What it does | Android |
| --- | --- | --- |
| Automatic | Darkens the app only if it has no dark theme | 10 and later |
| Always | Darkens it even if the app does not allow it | 17 |
| Never | Keeps the app's own colours | 10 and later |
| Dark layer | Umbra draws the app dark itself while it is in front | 10 and later |
| Invert colours | Inverts the whole screen while the app is in front. Photos look like negatives | 7 to 9 |

## How it works

```mermaid
flowchart TD
    A[An app comes to the front] --> B{Does it have its own dark mode?}
    B -- yes --> C[Left alone]
    B -- no --> D{Which Android?}
    D -- 17 --> E[The system darkens it, app by app]
    D -- 10 to 16 --> F[Umbra sets the system's force dark property just in time]
    F --> G{Is it still light?}
    G -- no --> H[Done]
    G -- yes --> I[Umbra draws a dark layer and keeps the photos]
    D -- 7 to 9 --> J[Only inverting the whole screen, if you choose it]
```

Umbra has two parts. The app shows the list and keeps your choices. `DarkService` runs in a process of its own that Shizuku starts as the shell user, and it is the only part with extra rights. It offers a few fixed operations, not a general shell.

### Android versions

| Android | Method |
| --- | --- |
| 17 | The system's own expanded dark theme, with its lists of apps (`accessibility_force_invert_color_*`). It survives a reboot, even before Shizuku starts |
| 10 to 16 | `debug.hwui.force_dark`. The property is device-wide, so Umbra follows which app comes to the front and sets it just in time. An app that is already open changes after a restart |
| 10 to 16, for apps that refuse | The dark layer. **Automatic** does this by itself for apps that stay light. On 17 it is there as a choice for single apps |
| 7 to 9 | The system cannot darken apps, so only inverting the colours is offered |

### Finding apps without a dark mode

`AppScanner` reads the app's theme, which usually says whether there is a dark version. If it does not, Umbra looks at the first page: an app that is dark without help is remembered and not touched again, and one that stays light is darkened from then on. Games, video, photo, map and camera apps are not looked at.

### The dark layer

Some apps tell Android not to darken them. For those, Umbra does it on the screen:

1. `Layers` has the system send a live copy of the display, which leaves out Umbra's own result.
2. `Tracker` finds the photos and follows them while the page scrolls, with the help of `Motion` and `ScreenReader`.
3. `Lens` draws each frame again with OpenGL. Light areas become dark, colours keep their hue, and photos stay as they are.

Each time the service starts, it tries this out in a corner of a few pixels. If the display cannot be copied, if the copy contains Umbra's own result, or if the app below would get no touches, it inverts the colours instead. It does the same if frames stop arriving.

### Photos that the system hides

Some shops, such as Amazon, blend their photos into the white of the page. When Android 17 darkens such a page, the photos and some buttons become nearly black on black. They are still there, in the lowest steps of brightness. While an app that the system darkens is in front, `Mend` looks for them and `Lens` draws them light again. When in doubt, a photo that can be seen comes before a dark page.

This only draws while the page changes. In an app with nothing to bring back, Umbra takes a short look from time to time, and less and less often while nothing changes. On a phone that is too slow for it, the page is shown as it is while it moves, and the photos come back when it stands still.

### Clock and battery

An app with a light page asks for black icons in the status bar, and Android 17 does not change that when it darkens the page. So `BarIcons` puts an empty window behind the status bar that makes them white. It cannot be seen or touched. Umbra allows itself to be shown over other apps for this, and Android may mention that in a silent notification.

## Limits

- With the dark layer, screenshots and recordings show the app in its own colours. The screen is drawn twice, which uses more battery while things move.
- From Android 12 on, the system throws away touches on an app below a layer that it does not trust. Umbra declares its layer as trusted and checks that. This works on Android 17, and has not been tried on 12 to 16. If an app does not react to touches, set it to **Never** and please open an issue.
- Photos that the system hides are found by what they look like. One that is missed stays dark, and now and then something dark may be made light.
- Windows that may not be copied, such as those of banks, are inverted as a whole.
- Umbra uses interfaces that Android does not document. An update of the system can break it.

## Tested

| Phone | Checked |
| --- | --- |
| Galaxy S24, Android 17, 120 Hz | Darkening by the system in 30 installed apps, hidden photos and buttons in Amazon while scrolling, start screens, status bar, notifications |
| Realme 5 Pro, Android 11, 60 Hz | Dark layer in Wallapop and AliExpress, rotation, light mode, tile, an app with its own dark mode |

Android 7 to 10 and 12 to 16 have not been tested on a phone. Reports are welcome.

## Build

You need JDK 17 or later and the Android SDK (platform 35). Set `ANDROID_HOME`, or put `sdk.dir=/path/to/sdk` in `local.properties`.

```sh
./gradlew testReleaseUnitTest assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

Without a key of your own, the app is signed with your computer's debug key. That is fine for your own phone. To publish it, create a key and put a `keystore.properties` next to this file. Git ignores both:

```properties
storeFile=umbra.jks
storePassword=…
keyAlias=umbra
keyPassword=…
```

## Source

| File | What it does |
| --- | --- |
| `Umbra.kt`, `MainActivity.kt`, `HomeScreen.kt`, `Theme.kt`, `DarkTile.kt` | State and choices, the screen and its look, the tile |
| `AppScanner.kt`, `Model.kt` | Which apps have a dark theme, and the rule for each app |
| `Link.kt`, `DarkService.kt` | Connection to Shizuku, and the service with the shell's rights |
| `LiveDark.kt`, `Layers.kt`, `Lens.kt` | The dark layer: when, where and how it is drawn |
| `Tracker.kt`, `Motion.kt`, `Pixels.kt`, `ScreenReader.kt` | Finding and following photos |
| `Mend.kt` | Finding the photos and buttons that the system made too dark |
| `BarIcons.kt` | White icons in the status bar |
| `stubs/` | Hidden Android interfaces, only needed to compile |

## License

[MIT](LICENSE)
