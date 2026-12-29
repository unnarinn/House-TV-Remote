# House TV Remote

A phone remote for Google TV, NVIDIA Shield, Android TV and more. You pair each TV once. After that, all of them are
connected when the app opens, so you can flip between them without waiting.

**Why I built it:**
I like the minimalist design of the Google Home remote, but its Enter key doesn't work in some apps. The Google TV remote's does, but it's buried inside the Google TV app. I also wanted custom keys for my TV on the Shield's remote, so I don't have to switch between the two. 

<table>
  <tr>
    <td width="33%"><img src="design/screenshots/remote-dark.png" alt="The remote in dark mode"></td>
    <td width="33%"><img src="design/screenshots/remote-light.png" alt="The remote in light mode"></td>
    <td width="33%"><img src="design/screenshots/tvs.png" alt="The menu with three TVs"></td>
  </tr>
  <tr>
    <td valign="top"><b>The remote</b><br>The phone's own volume buttons change the TV's volume.</td>
    <td valign="top"><b>Dark or light</b><br>It follows the phone's setting.</td>
    <td valign="top"><b>Flip between TVs</b><br>Touch the name and choose. Each TV has its own colour.</td>
  </tr>
  <tr>
    <td><img src="design/screenshots/favorites.png" alt="A remote with a favorites bar and four buttons of its own"></td>
    <td><img src="design/screenshots/apps.png" alt="The list of apps"></td>
    <td><img src="design/screenshots/side-by-side.png" alt="The remotes side by side"></td>
  </tr>
  <tr>
    <td valign="top"><b>Favorites bar</b><br>Two to five apps or keys on the remote itself.</td>
    <td valign="top"><b>Apps</b><br>Open an app on the TV from a list on the phone. A Shield lists all its apps. A Google TV has the well-known ones, and all of them with <a href="https://github.com/unnarinn/House-TV-Apps">House TV Apps</a> on the TV.</td>
    <td valign="top"><b>Side by side</b><br>Hold the name to see all your remotes and change them.</td>
  </tr>
  <tr>
    <td><img src="design/screenshots/add-button.png" alt="A remote with four empty places for buttons"></td>
    <td><img src="design/screenshots/keys.png" alt="The list of keys to choose from"></td>
    <td><img src="design/screenshots/settings.png" alt="The settings of a remote"></td>
  </tr>
  <tr>
    <td valign="top"><b>Add your own buttons</b><br>Each remote has four places for them.</td>
    <td valign="top"><b>Any key, for any TV</b><br>Choose from about 300 keys, or an app. A button can do one thing when pressed and another when held.</td>
    <td valign="top"><b>Settings</b><br>Name, colour and favorites bar, for each remote.</td>
  </tr>
</table>

It also does this:

- **Typing:** when a text field opens on the TV, the phone's keyboard comes up and types into it.
- **Voice:** touch the microphone and speak to the TV.
- **Reconnecting:** when the Wi-Fi drops, the app connects again by itself.

## Pair a TV

1. Connect the phone to the same Wi-Fi as the TV.
2. Touch **Add TV** and choose the TV.
3. Type the code that the TV shows.

A Shield shows one more code the first time you open its list of apps.

## Privacy

What you press, type and say goes straight from the phone to the TV. The app uses the internet for one thing: the icons of apps.
When it shows an app whose icon it does not have yet, it asks Google Play for it, so Google can see which app that is. There are no
ads, no accounts and no analytics.

## Build it

To install it on a connected phone you need JDK 21 and the Android SDK, with `ANDROID_HOME` pointing at the SDK.

```shell
git clone https://github.com/unnarinn/House-TV-Remote.git
cd House-TV-Remote/android
./gradlew installDebug
```

On Windows, use `.\gradlew.bat installDebug`.

## Credits

These projects worked out how the TVs talk to a remote, or wrote it down:
[androidtvremote2](https://github.com/tronikos/androidtvremote2),
[androidtv-remote](https://github.com/louis49/androidtv-remote),
[Unfolded Circle](https://github.com/unfoldedcircle/integration-androidtv),
[Libremote](https://github.com/sonalder-darlene/libremote-android-tv) and, for the Shield's list of apps,
[shrmt](https://github.com/bnema/shrmt).

## Licence

[GPLv3](LICENSE), © 2026 unnarinn. The font and the icons keep their own licences: [Instrument Sans](https://github.com/Instrument/instrument-sans)
the [SIL Open Font License](design/fonts/OFL.txt), and Google's
[Material Symbols](https://github.com/google/material-design-icons) the [Apache License 2.0](design/icons/LICENSE.txt).

---

Co-authored by Claude. Not made by or connected to Google or NVIDIA.
