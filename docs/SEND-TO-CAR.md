# Send to CLA: routes from the iPhone to the car

Share a place from Waze, Apple Maps or any app on the iPhone and the car's Waze starts navigating to it, in the
Home screen's Waze panel. It works over the car's SIM data, with or without the phone connected to the car.
(docs/REQUIREMENTS.md C6, owner's choice of relay: ntfy.sh.)

```
iPhone Share sheet ──► "Send to CLA" Shortcut ──POST──► https://ntfy.sh/<secret topic>
                                                              │  (one streaming subscription, SIM data)
CLA Home on the head unit ◄───────────────────────────────────┘
   validates the message ──► waze://?ll=…&navigate=yes  or  waze://?q=…&navigate=yes ──► Waze (Home panel)
                         └─► "Route from iPhone"
```

The secret topic is the only key. Nothing in this file contains it, and nothing on the car logs it.

## 1. The secret topic (once, on the Mac, then onto the car)

The topic is **not in the APK** (owner decision, 2026-11-21, REQUIREMENTS C6). It lives in one file on the Mac,
`~/.config/cla-home/ntfy_topic`, and a deploy step copies it into CLA Home's private storage on the head unit. The
build never reads it, so rebuilding and reinstalling don't touch it.

**Format:** 24 to 64 characters of `A-Z a-z 0-9 _ -` (make it 32), optionally followed by one line ending, nothing
else. To create one without ever displaying it:

```sh
mkdir -p ~/.config/cla-home && chmod 700 ~/.config/cla-home
LC_ALL=C tr -dc 'A-Za-z0-9_-' < /dev/urandom | head -c 32 > ~/.config/cla-home/ntfy_topic
chmod 600 ~/.config/cla-home/ntfy_topic
```

Treat the topic like a password: don't paste it into chats, notes, screenshots or commit messages.

**Put it on the car.** `deploy/install.sh` does this right after installing the APK (step 6). To provision a new or
rotated topic later, without rebuilding or reinstalling, run the step on its own with the car parked:

```sh
ANDROID_SERIAL=192.168.100.15:5678 deploy/provision-ntfy.sh --dry-run   # see every change first
ANDROID_SERIAL=192.168.100.15:5678 deploy/provision-ntfy.sh
```

It:

1. Checks the Mac file without printing it (a malformed file stops it, and `install.sh` stops at step 1, before
   anything on the unit changes; a missing file only skips the step, and Send to CLA stays off).
2. Sends the topic to the unit through adb's **stdin**, never as a command-line argument, into
   `/data/user_de/0/app.clahome/files/ntfy_topic` (the app's device-protected storage, readable straight after a
   cold boot). The file is owned by CLA Home's uid, mode 600, in a folder with mode 700, with its SELinux label
   restored.
3. Checks the file **on the unit** and prints only `OK` or `FAIL`, then checks the bytes match the Mac file (SHA-1s
   compared on the Mac, never shown).
4. Restarts CLA Home so the relay reads the topic at once (`--no-restart` skips this; the relay also reads the file
   again every time the screen comes on or the unit wakes).

It is idempotent: if the unit already has the same topic with the right owner and modes, it changes nothing.
`deploy/provision-ntfy.sh --remove` deletes the topic from the unit (Send to CLA turns off), and
`deploy/rollback.sh` deletes it when it removes the app.

**If Settings says "Not set up"**, the unit has no valid topic (the relay's status reports whether the file is
missing, invalid or unreadable). Run `deploy/provision-ntfy.sh`.

## 2. Get the publish URL onto the iPhone

Once the topic is on the car (section 1): **Apps → Settings → Send to CLA** shows a QR code of the publish URL
(`https://ntfy.sh/<topic>`), behind "Show setup code", only while parked. Point the iPhone camera at it and copy the
link (long-press the link → Copy). That is the only place the URL is shown. Before provisioning there is no QR, only
the "Not set up" status.

## 3. Build the Shortcut (iPhone, Shortcuts app)

1. Open **Shortcuts** → **+** (new shortcut). Name it **Send to CLA**.
2. Tap the **ⓘ** (details) button → turn on **Show in Share Sheet**. Back in the editor, set the first line to:
   **Receive** *URLs, Text, Locations, Maps links* **from** *Share Sheet* → **If there's no input:** *Ask For* →
   *Text* (prompt: "Where to?"). That lets you also run it from Siri or the widget and type an address.
3. Add the action **Text** and put the **Shortcut Input** variable in it. (This turns a shared link, location or
   text into plain text.)
4. Add the action **Get Contents of URL**:
   - **URL:** paste the publish URL from step 2.
   - **Method:** POST
   - **Headers:** add `Firebase` = `no` (keeps the message off Google's push service; the car doesn't need it).
     Optionally `Title` = `Send to CLA` (ignored by the car).
   - **Request Body:** *File* → choose the **Text** variable from step 3.
5. Optional: add **Show Notification** with "Sent to CLA".
6. Tap **Done**.

Don't add a `Cache: no` header: the car fetches the last 30 minutes from ntfy's cache when it connects, which is
what makes "send it before you get in the car" work.

## 4. Use it

- **Waze (iPhone):** open a place or a planned drive → **Share** → **Send to CLA**.
- **Apple Maps:** open a place → **Share** (or ••• → Share) → **Send to CLA**.
- **Anything else with an address** (Messages, Mail, a web page): select the address → **Share** → **Send to CLA**.
- **Siri / widget:** "Send to CLA", then type or dictate an address.

Within a few seconds the car's Waze starts navigating and "Route from iPhone" appears over the music column.
You can send it up to **30 minutes before** getting in: the car picks it up when it connects after starting.

## 5. What the car accepts

Every message is validated on the car before anything happens. It accepts only:

| Shared content | Example | Becomes |
| --- | --- | --- |
| A Waze link | `https://waze.com/ul?ll=51.50135,-0.14189&navigate=yes`, `https://waze.com/ul/hgcpuvpk44`, `https://ul.waze.com/ul?place=…&ll=…`, `https://waze.com/ul?q=…` | coordinates or a search |
| `ll=lat,lon` anywhere in the text | an Apple Maps link `https://maps.apple.com/?…&ll=51.5007,-0.1246…` (the link itself is never opened) | coordinates |
| A bare coordinate pair | `51.5007, -0.1246` | coordinates |
| A plain address or place name, with no link in it | `10 Downing Street, London` | a Waze search, navigate to the first result |

Ignored (nothing happens, and the content is not logged):

- any other link (Google Maps, short links, web pages): the car never opens a URL;
- messages over 2 KB, older than 30 minutes, or already handled (each message id is used once, also across
  restarts and the 30-minute replay);
- text with control characters, app/URL schemes (`intent:`, `javascript:`, `tel:` …) or more than 200 characters.

If several routes arrive at once (e.g. the replay after the car starts), only the newest one is started.
The car only ever starts **Waze navigation** with a `waze://` intent addressed to the Waze app.

## 6. How the car side behaves

- One streaming subscription (`GET https://ntfy.sh/<topic>/json?since=30m`) over the SIM (or Wi-Fi/hotspot when
  connected). HTTPS only.
- Reconnects with exponential backoff (2 s doubling to 5 min, with jitter); immediately when the network returns.
- Paused while the screen is off and while the unit is in MCU standby (ACC off); reconnects on wake.
- Status: **Apps → Settings → Send to CLA**: *Listening*, *Connecting*, *Offline* (no network or backing off),
  *Paused* (screen off / standby) or *Disabled* (no valid topic on the unit; the reason says missing, invalid or
  unreadable, and how to fix it: section 1).
- The topic file is read once when the app starts and again on every wake (screen on, MCU wake), off the main thread.
  A changed topic restarts the stream; a removed one stops it.
- Started routes are rate limited: at most one every 30 s and five per 10 minutes; the rest are dropped
  (`RATE_LIMITED`). A burst (the replay after a reconnect) starts only the newest route.
- Only accepted routes are remembered (64 ids), plus the time of the newest one: anything older is a replay, even if
  its id was forgotten.
- On screen, under the setup QR, Settings shows the three essential steps (copy the link, POST it from the
  Shortcut, Share Sheet on). This file is the full guide.

## 7. Privacy and rotating the topic

- Anyone who knows the topic can send the car a destination (and nothing else), and can read the destinations you
  share from ntfy.sh's cache. ntfy.sh is a public service: messages sit in its cache for up to 12 hours. Don't send
  anything you wouldn't put in a navigation app.
- **Where the topic is.** On the Mac in `~/.config/cla-home/ntfy_topic` (mode 600), and on the unit in
  `/data/user_de/0/app.clahome/files/ntfy_topic`, owned by CLA Home's uid with mode 600: other apps on the unit can't
  read it. It is not in the APK, in `BuildConfig`, in the R8 mapping or in any build output (checked on the debug and
  release builds of this change, without printing it). Root can still read it, and this unit's adb runs as root on Wi-Fi with no
  authentication: keep network adb off when not deploying (docs/SECURITY.md).
- **In transit.** Provisioning sends the topic over the adb connection, which over Wi-Fi is unencrypted. Provision
  over USB, or on a network you trust (home Wi-Fi, not a public one).
- **Never share the Shortcut** (iCloud link, AirDrop): it embeds the publish URL.
- **To rotate:** create a new topic (section 1), run `deploy/provision-ntfy.sh` (no rebuild, no reinstall), then
  update the URL in the Shortcut from the new QR (section 2 and 3.4). Old messages to the old topic are ignored.
- **To turn it off:** `deploy/provision-ntfy.sh --remove`.

## 8. Related owner setup (DEVICE-STAGE, with the owner)

- **Same Waze account on both devices** (REQUIREMENTS C5, K6): sign in to Waze on the car with the same account
  as the iPhone (Waze → Settings → Account). Favourites, Home/Work and recent destinations then sync, so most
  trips can also be started on the car directly.
- **Turn prompts over the music** (C4): leave the stock "navigation mixing" setting on (Mercedes system settings);
  CLA Home doesn't change it.
- **iPhone Shortcut** (K7): sections 2–3 above, done once with the owner.
