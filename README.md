# Snapswitch

Point your arm at a lamp and snap your fingers to switch it. A Wear OS app for
[Home Assistant](https://www.home-assistant.io/).

## How it works

1. **Sign in** on the watch with your Home Assistant username and password. Servers on your
   network show up on their own; otherwise type the address. Use an admin account: only admins
   can read rooms and labels.
2. **Teach a device**: Menu → *Teach a device*, pick it (grouped by room) and raise your arm
   toward it. A wrist tap starts the recording: for 8 seconds, keep pointing at it while you
   sweep around it and take a few steps around the room, so it's known from wherever you'll
   stand. Teaching it again refines what it learned (see [Pointing](#pointing)).
   - **Refine**: in *Taught devices*, hold a device to give it another sweep, for example when
     pointing at it drifts. To start over (it moved), tap it to forget it, then teach it again.
3. **Point and snap.** Raise the arm with the watch toward the device. When the aim settles on
   it, the watch **taps your wrist once**, the rim glows and the name shows. Then snap with the
   watch hand.

| Pointing at | A snap |
|---|---|
| Light, switch, fan, humidifier, siren, input boolean | On / off |
| Cover, valve | Open / close (garage doors, gates and doors need a second snap to open) |
| Lock | Lock; **unlocking needs a second snap** within 4 s (two wrist taps ask for it) |
| Media player | Play / pause (turns on if it's off) |
| Climate | Off, or back on |
| Vacuum, lawn mower | Start / send home |
| Scene, script, button | Run / press |
| Automation | Runs its actions (never switches the automation off) |

- **Crown**: turn it while pointing at a light to dim it (fans: speed, media: volume, covers:
  position).
- **"…or the reading light?"**: when two taught devices are close together, the other one is
  offered under the name. Tapping it switches to it, and teaches the watch that this spot means
  that device.
- **Pause**: tap the dot at the top of the screen (hollow = paused), or Menu → *Snaps*.
- **Status dot**: dim means nothing near the aim, bronze means something's close, and amber
  means locked on, so a snap will act.
- **Only on screen**: the sensors and the Home Assistant connection run only while the app is
  open, and stop 15 s after it leaves. Add the *Snapswitch* tile to open it in a swipe and a tap.
  *Settings → Keep screen on* holds the screen for a while after you last pointed at something.
- **Limit the list**: give entities, devices or areas a `snapswitch` label in Home Assistant and
  only those are offered for teaching.

## Network

The app talks to Home Assistant directly (unlike Hearth's watch app, which goes through the
phone). Each time it connects, it tries the route that last worked and falls back to the other:

- **The watch's own Wi-Fi** (requested while the app is open): lowest latency, and reaches a
  server on the home network.
- **The default route** (usually the phone, over Bluetooth): this is the one that works for a
  server only reachable over the phone's VPN, like a Tailscale `100.x` address.

Plain `http://` is allowed. For `https://`, the server needs a certificate the system trusts:
self-signed ones are refused. On Android 17 the app asks for *local network* access at sign-in;
without it, only a public address can be reached.

## Snap detection

`app/src/main/java/dev/snapswitch/gesture/SnapDetector.java` is plain Java, tuned on
recordings from a Pixel Watch 2 (`captures/`, made with Flick's logger). A snap with the watch
hand is one sharp jolt that **rings in place**, while lookalikes **shove the arm**:

- jerk (largest change between two accelerometer readings) of at least 12 m/s² (soft snaps:
  15–20; walking, typing, raising the wrist: under 11);
- alone: no other jolt for 400 ms before or 250 ms after, and over within 250 ms;
- peak acceleration away from gravity at most 1.25× the jerk (snaps 0.56–1.22×; claps, knocks,
  slaps and setting the arm down 1.3–2.7×);
- wrist rotation during the jolt mostly about the forearm, at most 20 rad/s.

The snap acts on whatever the arm was locked on just *before* the jolt, since the snap itself
throws the aim off.

| Recording | Snaps detected |
|---|---|
| `snap01_armout` (12 snaps, arm out) | 11 |
| `snap02_variety` (12: up, down, soft, right after raising the arm) | 12 |
| `snap03_offhand` (8 snaps with the other hand) | 0, as expected: the watch barely moves |
| `snapneg01_lookalikes` (claps, knocks, slaps, arm set down, fist bumps, table taps) | 0 |
| Flick's 12 everyday-movement and gesture recordings | 0 |
| Flick's `pinchneg01_lookalikes` (unlabelled) | 4, at 15–19 s, where the jolts look like snaps |

All of it is one person's snaps (watch on the right wrist). The forearm-rotation check doesn't
depend on which way the wrist turns, so it should hold on the left wrist too, but that's untested.

## Pointing

The forearm runs along the watch's x axis. Its direction in the world comes from the rotation
vector sensor, which fuses the compass with the gyroscope. From a different spot in the room, a
device lies in a different direction, and indoor compasses read differently near metal and
speakers. That's why the sweep asks you to walk a few steps: it records the device from several
spots at once.

**What a device knows** (`aim/AimModel.kt`): a cloud of recorded directions, up to 400, each with
a confidence weight from 0 to 1. The arm points at a device when its *effective angle* to some
sample is within 10°. The effective angle is the true angle plus up to 8° of doubt for low
weight: a fully trusted sample counts at its true angle, a half-trusted one needs 4° more
precision. The aim locks after settling for 150 ms and holds until it's 14° away.

**How it learns** (`Learn`): nothing is replaced, and new evidence reweights old.

- **Teaching again**: old directions the new sweep confirms (within 3°) go back to near full
  trust. Ones it doesn't confirm fade to 80%. That's gentle on purpose: a sweep from another
  spot in the room *should* disagree with the first spot. A direction drops out once its
  weight falls below 0.15, which takes about 8 sweeps that never confirm it.
- **Snaps**: 6 s after a snap that worked, the directions that put the aim there gain trust.
  If none was close, the direction the arm pointed is added at half weight, so the device
  follows the compass where it drifts. This is what keeps the spots you actually use strong.
  Snapping the same device again within those 6 s (switching it straight back: wrong device)
  cancels the lesson. So does a snap made while two devices were hard to tell apart.
- **Corrections**: picking "…or the reading light?" adds that direction to the reading light
  at full trust, and halves the trust of the other device's directions there.

Saved targets from the first version (plain direction lists) load as full-trust samples.

The watch can't tell where in the room you're standing, so it doesn't try to triangulate a
device's real position. It learns which recorded directions to trust instead.

## Building

Same toolchain as Hearth and Flick: AGP 9.5.2, Kotlin 2.4.21, Gradle 9.9.2, compileSdk 37.2,
minSdk 30.

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest
adb -s <watch> install -r app/build/outputs/apk/debug/app-debug.apk
```

The unit tests replay `captures/` through the detector, and cover pointing and what each snap
does. To try the detector on new recordings from the host:

```sh
javac -d /tmp/h app/src/main/java/dev/snapswitch/gesture/SnapDetector.java tools/SnapHostTest.java
java -cp /tmp/h SnapHostTest captures/*.csv
```

To record more snaps, use [Flick](https://github.com/draumaz/flick)'s **Flick Logger** with its `rec.sh start <label>`
/ `stop captures/`. On the watch, `adb logcat -s SNAPSWITCH` logs every snap with its measurements.

## Not included (yet)

Bluetooth room recognition, pointing with the phone, webhooks, colour picking, themes and
sounds, and exporting what the watch has learned.

## Credits

The Home Assistant WebSocket session (`HaSocket`), credential store and watch haptics are
adapted from [Hearth](https://github.com/draumaz/hearth) (GPL-3.0-or-later). Sensor handling, the recording format and
wrist taps come from [Flick](https://github.com/draumaz/flick).
