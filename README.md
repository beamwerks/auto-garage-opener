# Auto Garage Opener for NEMESIS

Closes your garage door when you drive away from home and opens it when you come back. It runs as a
NEMESIS package on Hyundai, Kia and Genesis Gen5W head units (Android 4.4) and watches the car's GPS. When
you drive away it calls your **close URL**, and when you come back it calls your **open URL**.

It began as the car version of the GarageField data field for Garmin watches, and takes the same
settings, so where this page says "as on the watch", that is the field it means. Its package ID is still
`garage.field`.

It needs:

- NEMESIS 1.18 or newer on the head unit. The package declares `depends=usb-handler@>=1.18.0`.
- An internet connection on the head unit, such as your phone's hotspot over Wi-Fi.
- A door service you can reach from the internet, with separate open and close actions (see
  [Toggles](#toggles-read-this)).

## Install

From the **NEMESIS Package Store**: find *Auto Garage Opener* in NEMESIS Manager's Store and install it.

From a USB stick:

1. Build it (see [Build and test](#build-and-test)), or take `dist/` from a build.
2. Copy the **contents** of `dist/usb/` to the root of a USB stick: `NEMESIS.data` and the `packages/`
   folder.
3. With the head unit running, plug in the stick and confirm the install. To update later, do the same;
   your settings are kept.

`dist/garage.field.zip` is the package itself, for the Package Store or any other NEMESIS install path.

## Set it up

There is no app to open. After the install, open **NEMESIS Manager → My Packages → Auto Garage Opener**. NEMESIS
draws the settings on the package's page from `NEMESIS.data`:

| Section | Setting | Key | Notes |
| --- | --- | --- | --- |
| | Open and Close Automatically | `enabled` | On by default |
| | Status | `status` | What it is doing: "Closed the door at 7:42. Opens it when you come back." |
| Home | Home Latitude, Home Longitude | `latitude`, `longitude` | Same as the watch |
| | Use the Car's Position as Home | button | Park at the garage door and press **Set**. Easier than typing |
| | Open Distance | `opendistance` | Default 75 m, as on the watch. **In a car use 150 to 300 m**, so the door is open when you get there |
| | Close Distance | `closedistance` | Default 10 m |
| Garage Door Service | Open URL, Close URL | `openurl`, `closeurl` | `http://` or `https://` |
| | Open Body, Close Body | `openbody`, `closebody` | See [What is sent](#what-is-sent) |
| | Username, Password for URL | `username`, `password` | Basic authentication, as on the watch |
| | Extra Header | `header` | New. `Name: value`, such as `Authorization: Bearer abc123`. Goes to both URLs |
| | Second Extra Header | `header2` | New. Shows once the first is set |
| Try It | Test GPS and Connection | button | Checks the GPS, your settings and that the server answers. The door does not move |
| | Open the Door Now, Close the Door Now | buttons | Call one URL once. They ask first |

Then:

1. Park at the garage door and press **Set** under *Use the Car's Position as Home*.
2. Enter the open and close URLs, plus a body, username, password or header if your service needs them.
3. Press **Test**. The line under the button tells you whether the GPS works and the server answers, and
   names any setting that needs fixing.
4. Press **Open** and **Close** once each to see the door move.

You can also change settings from a shell on the unit, for example
`nemesis setting set garage.field openurl "https://example.com/open"`. To press a button from a shell:
`nemesis setting run garage.field test`.

Every value can be up to 255 characters. A Home Assistant long-lived token (about 183 characters) fits in
the Extra Header, with `Authorization: Bearer ` in front.

## What is sent

The body decides the request:

| Body | Request |
| --- | --- |
| Empty | `GET`, as on the watch |
| `a=1&b=2` | `POST` of those form fields, `application/x-www-form-urlencoded`, as on the watch |
| Starts with `{` or `[` | `POST` of the body exactly as written, `application/json`. It must be valid JSON; **Test** shows where it is not (curly quotes from the keyboard, for one) |
| Anything, with an Extra Header `Content-Type: ...` | `POST` of the body exactly as written, with that type. Without a body it is a `GET` |

- With a username, it sends `Authorization: Basic ...`.
- An Extra Header with the name of a header the request sets itself replaces it. Those are
  `Authorization`, `Content-Type`, `User-Agent` and `Accept`. So `Authorization: Bearer ...` replaces the
  username and password.
- `Host`, `Content-Length`, `Connection`, `Transfer-Encoding` and the other framing headers cannot be set.
- Any 2xx answer counts as done. Redirects are followed, up to 5. The password and the Extra Headers go
  only to the server in the URL. A redirect to another server drops them; a move from `http://` to
  `https://` on the same server keeps them.
- Only `GET` and `POST`. There is no `PUT` or `DELETE`.

## Examples

**Home Assistant**, through Home Assistant Cloud or your own HTTPS address. Create a long-lived access
token under your profile, then:

```
Open URL      https://YOUR-ID.ui.nabu.casa/api/services/cover/open_cover
Open Body     {"entity_id": "cover.garage_door"}
Close URL     https://YOUR-ID.ui.nabu.casa/api/services/cover/close_cover
Close Body    {"entity_id": "cover.garage_door"}
Extra Header  Authorization: Bearer YOUR-LONG-LIVED-TOKEN
```

**Home Assistant webhook automations.** Use one automation for open and one for close, each with a
webhook trigger set to `local_only: false`. Webhooks take `POST`, so give a body:

```
Open URL      https://YOUR-ID.ui.nabu.casa/api/webhook/garage-open-SOME-RANDOM-TEXT
Open Body     {}
Close URL     https://YOUR-ID.ui.nabu.casa/api/webhook/garage-close-SOME-RANDOM-TEXT
Close Body    {}
```

**IFTTT Webhooks**, with one applet each for open and close:

```
Open URL      https://maker.ifttt.com/trigger/garage_open/with/key/YOUR-KEY
Close URL     https://maker.ifttt.com/trigger/garage_close/with/key/YOUR-KEY
```

**An API that wants a key in a header and plain text** (openHAB and the like):

```
Open URL             https://example.com/rest/items/GarageDoor
Open Body            UP
Close Body           DOWN
Extra Header         Authorization: Bearer YOUR-TOKEN
Second Extra Header  Content-Type: text/plain
```

The settings you used on the watch work unchanged.

## Toggles: read this

The car calls *close* when you leave and *open* when you return. If both URLs press the same button, as a
plain relay or a single-button opener does, a missed or repeated call leaves the door doing the opposite of
what you want. For example, it could open as you drive away. Use a service with separate open and close
actions that do nothing when the door is already there. Home Assistant's `cover.open_cover` and
`cover.close_cover` work this way, and so do most smart garage controllers.

## How it decides

- **At start**: within the Open Distance or 150 m of home, whichever is larger, it counts you as home.
  The watch uses 1000 m.
- **Close**: you are driving away (faster than 3 m/s), farther than the Close Distance and the GPS
  accuracy, for two GPS fixes in a row.
- **Open**: you have driven at least 500 m since leaving, and you come within the Open Distance. This keeps
  it from opening the door right after closing it.
- After each door call it waits 60 s before the next. A failed close is retried every 15 s for 10 minutes.
  A failed open is retried every 5 s for 3 minutes.
- It uses only GPS fixes at most 10 s old and accurate to 50 m. It checks every second near home and less
  often far away.

## Good to know

- **Security.** NEMESIS keeps settings in `/data/nemesis/settings/garage.field`, which every app on the
  head unit can read. That includes the password and the Extra Headers. *Secret* only hides them on screen
  and in the log. Use a token that can do no more than move the door, if your service allows it.
- **HTTPS.** Android 4.4 has none of the ciphers most servers now require. The package brings its own TLS
  1.2/1.3 from BouncyCastle, which checks certificates with the unit's trusted roots plus current ones in
  `roots.pem` (Let's Encrypt's, for one). The BouncyCastle licence is in `package/licenses/`.
- **Home network URLs** (192.168.x.x) work only while the head unit is on your home Wi-Fi. Use an address
  that works from anywhere.

## When something is wrong

- Press **Test** and read the line under the button.
- Logs are in `/data/nemesis/logs/garage.field/`. `geofence.log` has each decision and door call,
  `gps.log` is the GPS keeper, and `buttons.log` has the details behind the buttons.
- From a shell on the unit:
  - `sh /data/nemesis/apps/garage.field/bin/run.sh gps` prints what the GPS reports.
  - `sh /data/nemesis/apps/garage.field/bin/run.sh probe https://your.server/` checks DNS, the route and
    HTTPS to a server.

## Build and test

```
python build.py          # or build.bat
python build.py test     # also runs the host tests
```

It needs JDK 11 or newer and the Android SDK (build-tools for d8 and R8, and any platform's
`android.jar`). It compiles against Java 8 and checks every Android call exists on API 19. R8 shrinks
BouncyCastle (from `lib/`) to the parts in use. Then it writes `dist/garage.field.zip` and `dist/usb/`.

The tests run on the computer with no device. They cover the GPS parsing, the geofence (drives, retries,
GPS jumps), the requests (form, JSON, headers, redirects), and TLS against local servers, including wrong
names and unknown roots.

## Third-party code

- `lib/` holds BouncyCastle 1.87 (bcprov, bctls and bcutil, jdk15to18 builds, from Maven Central), under
  the MIT-style BouncyCastle licence in `package/licenses/bouncycastle.txt`. The package carries the parts
  in use.
- `tools/make_nemesis_package.py` is an unchanged copy of the packaging tool from the NEMESIS project,
  [xwtk/hmg_nemesis](https://github.com/xwtk/hmg_nemesis) (`NEMESIS Source/tools/`, commit `83ffc52`),
  under the GNU AGPL 3.0 in `tools/LICENSE-AGPL-3.0.txt`. It runs only at build time and is not part of
  the package.
