# HAlarm Clock

An alarm clock for Android that can tell [Home Assistant](https://www.home-assistant.io/) when it will ring, so
that the lights, the heating or the coffee can be ready when you wake up.

It does what an alarm clock should do, and rings at the time you set. What is special is a switch on every alarm:
turn it on, and a date and time sensor in Home Assistant always has the time of the next alarm.

| Alarms | An alarm | Ringing |
| --- | --- | --- |
| <img src="docs/alarms.png" width="250" alt="The list of alarms, with a house at those that are for Home Assistant"> | <img src="docs/edit.png" width="250" alt="The page of one alarm, with name, sound and Home Assistant"> | <img src="docs/ringing.png" width="250" alt="The screen while an alarm rings, with Snooze and Dismiss"> |

## Install

Download the APK of the [latest release](https://github.com/Johboh/alarm-clock/releases/latest) on the phone and
open it. Android asks once if your browser may install apps.

When you open the app, it looks for a newer release here, at most once an hour, shows what is new and can install
it. A setting turns that off. The app checks that the download is complete, newer, and signed with the same key as
the app you have. Android asks once if HAlarm Clock may install apps.

To try new changes before they are released, choose Beta in the settings, under **About and updates**. You then
get the betas and the releases, whichever is newest. Android can't go back to an older version: if you choose Stable
again, you keep the beta until the next release.

## Alarms

- Ring once, every day, on weekdays, or on any days you choose.
- Give an alarm a name. The list keeps its order, also when you change or turn off an alarm. To move one, hold it
  and drag it.
- **Skip next time** leaves out one time of a repeating alarm. The list then says which day is skipped and when it rings
  after that, and **Don't skip** brings it back.
- In the last hour before the next alarm, a silent notification shows its time, with a button to skip it. An alarm
  that rings once is turned off by that.
- The sound is one of the phone's, a file of your own, or none. The app keeps its own copy, so the alarm still has
  its sound if the file is removed.
- A ringing alarm fills the whole screen, also when the phone is locked. While you use the phone it is a notification
  with Snooze and Dismiss. If you turn off **Show the alarm on the lock screen**, a locked phone only shows that
  notification too.
- When headphones are connected, you hear the alarm both in them and from the phone's speaker, so that it also wakes
  you if you aren't wearing them. In the settings you can choose to only hear it in the headphones.
- One setting decides whether alarms vibrate, and every alarm can have its own choice instead.
- You also choose how long a snooze is, when an alarm that nobody answers stops, and whether alarms start quietly and
  get louder, which they do unless you change it.
- Dark or light, as the phone is or as you choose.

## Home Assistant

### 1. Make the sensor

In Home Assistant, go to **Settings > Devices & services > Helpers > Create helper > Date and/or time**. Name it
`Next alarm` and choose **Date and time**. It becomes `input_datetime.next_alarm`, which is what the app uses unless
you change it. Two more, [to skip an alarm](#skip-an-alarm-from-home-assistant) and
[to know what was skipped](#know-what-was-skipped), are optional.

Or in `configuration.yaml`:

```yaml
input_datetime:
  next_alarm:
    name: Next alarm
    has_date: true
    has_time: true
```

### 2. Make a token

Open your profile in Home Assistant (your name, at the bottom left), then **Security > Long-lived access tokens >
Create token**. Copy it: it is shown only once.

### 3. Fill it in

In the app, the gear opens the settings, and **Connection and sensors** has the page for Home Assistant.
**Test connection** looks if the sensors are there and have both date and time, changes nothing, and tells you if
something is wrong. **Save** starts to use what you have filled in. To remove the connection, empty the address and the
token, and save.

An address without `http://` or `https://` gets `http://` and port 8123: `homeassistant.local` becomes
`http://homeassistant.local:8123`. An `https://` address needs a certificate that the phone trusts, which includes
one that you have installed on the phone yourself.

### 4. Turn it on for an alarm

Open an alarm and turn on **Tell Home Assistant about this alarm**. In the list it then has a house:

| House | |
| --- | --- |
| Green | This is the next alarm, and Home Assistant has its time. |
| Yellow | Home Assistant has another time: that of an earlier alarm, or this one is on its way. |
| Red | Home Assistant could not be reached, or refused. |
| Grey | The alarm is off, or Home Assistant is not set up yet. |

Tap the house to see the sensor, what it has, and the [log](#log) of the contact with Home Assistant.

An alarm can have a sensor of its own, for example `input_datetime.gym`. The others share the one in the settings,
which has the first of their times.

The alarms of [other apps](#alarms-from-other-apps) can be told to Home Assistant too.

### What the sensor has

- The time at which an alarm rings next, as soon as you save it or turn it on.
- While an alarm rings, the time of that alarm, until you snooze or dismiss it or it stops by itself. If you are very
  fast, the sensor waits until 10 seconds after the alarm began to ring. An automation at the time of the alarm then
  also runs if the clock of Home Assistant is a little behind.
- After a snooze, the time at which it rings again: if you snooze the alarm of 07:00 for 10 minutes, the sensor has
  07:10. An automation at the time of the alarm runs again then. After you dismiss the alarm, the sensor has the next
  one.
- Never a skipped alarm: as soon as you skip one, the sensor has the one after it. What was skipped is in
  [a sensor of its own](#know-what-was-skipped).
- `1970-01-01 00:00:01` (UTC) when no alarm is on, because a date and time helper can't be empty.

The app looks what the sensor has whenever you open it, around every alarm, and every six hours. If somebody changed
it there, or Home Assistant started with another time, the app puts it right.

If Home Assistant can't be reached, the app tries again until it can, and the list says so. It also tries as soon as the
phone gets another connection, such as the Wi-Fi at home, mobile data or a VPN.

### Automations

At the time of the alarm:

```yaml
automation:
  - alias: "Lights on when the alarm rings"
    triggers:
      - trigger: time
        at: input_datetime.next_alarm
    actions:
      - action: light.turn_on
        target:
          entity_id: light.bedroom
```

20 minutes before it:

```yaml
    triggers:
      - trigger: time
        at:
          entity_id: input_datetime.next_alarm
          offset: "-00:20:00"
```

### Skip an alarm from Home Assistant

Home Assistant can skip an alarm, for example because it sees that you are already up. It does that by writing the
time of that alarm in a second date and time helper. In the same way it can end a snooze, so that the alarm doesn't
ring again.

In Home Assistant, make one like the first and name it `Skip alarm at`. It becomes `input_datetime.skip_alarm_at`,
which is what the app uses unless you change it in the settings. Or in `configuration.yaml`:

```yaml
input_datetime:
  skip_alarm_at:
    name: Skip alarm at
    has_date: true
    has_time: true
    icon: mdi:alarm-off
```

An automation that skips the next alarm when there is movement in the kitchen, in the two hours before it:

```yaml
automation:
  - alias: "Already up: no alarm"
    triggers:
      - trigger: state
        entity_id: binary_sensor.kitchen_motion
        to: "on"
    conditions:
      - condition: template
        value_template: >
          {{ 0 < state_attr('input_datetime.next_alarm', 'timestamp') - now().timestamp() < 2 * 3600 }}
    actions:
      - action: input_datetime.set_datetime
        target:
          entity_id: input_datetime.skip_alarm_at
        data:
          datetime: "{{ states('input_datetime.next_alarm') }}"
```

Keep the condition. Once an alarm is skipped, the sensor has the time of the one after it, and without the condition
the next movement would ask to skip that one too.

How it works:

- The app looks at the helper 2 minutes before an alarm, again half a minute before it, and whenever it sends
  something or you open it. It keeps no connection, which a sleeping phone would lose. So until then the phone, and
  the sensor, can still show the alarm.
- **If Home Assistant doesn't answer, the alarm rings.** The same if you are not at home, and Home Assistant can only
  be reached from there.
- Only the alarm that rings at exactly that date and time is skipped, to the minute. If there is none, because it was
  moved, turned off or deleted, or if the time has passed, nothing is skipped: never another alarm instead.
- Every time counts once. If you tap **Don't skip** in the app, the alarm rings, although the helper still has its
  time.
- It can be a later time than that of the next alarm, such as the day after tomorrow. The alarms before it still ring.
- Only alarms with **Tell Home Assistant about this alarm** can be skipped. A repeating alarm skips that one time, and
  an alarm that rings once is turned off.
- If the time is that at which a snoozed alarm rings again, the snooze ends and the alarm is dismissed. That is no
  skip, as the alarm has rung, so it isn't told as [a skipped alarm](#know-what-was-skipped).
- A notification says what was skipped. If you don't want it, tap **Notify me when Home Assistant skips an
  alarm** in the settings, and turn it off on the page of Android that opens.
- Without the helper, or with the field left empty, everything else works as before.

### Know what was skipped

When an alarm is skipped, in the app or by Home Assistant, `input_datetime.next_alarm` moves on at once. A third
date and time helper, `input_datetime.skipped_alarm`, then gets the time that was skipped. So Home Assistant can decide
what a skip means: if you were just up before the alarm, you may still want the lights and the radio, but not if you
skipped it the evening before.

```yaml
input_datetime:
  skipped_alarm:
    name: Skipped alarm
    has_date: true
    has_time: true
    icon: mdi:alarm-snooze
```

This turns on the lights at the time of the alarm, also if it was skipped less than two hours before:

```yaml
automation:
  - alias: "Lights on, also when I was up before the alarm"
    triggers:
      - trigger: time
        at: input_datetime.next_alarm
      - trigger: time
        at: input_datetime.skipped_alarm
        id: skipped
    conditions:
      - condition: template
        value_template: >
          {{ trigger.id != 'skipped'
             or now() - states.input_datetime.skipped_alarm.last_changed < timedelta(hours=2) }}
    actions:
      - action: light.turn_on
        target:
          entity_id: light.bedroom
```

- It is only set when an alarm is really skipped, and only for alarms with **Tell Home Assistant about this
  alarm**. Turning an alarm off, changing or deleting it, or
  ending a snooze is not a skip.
- If you tap **Don't skip** for the alarm that it has, or turn on again an alarm that rings once, it goes back to
  `1970-01-01 00:00:01` (UTC), as for no alarm.
- The app sets it once and leaves it alone after that, so an automation can clear it. Without contact with Home
  Assistant, it is set as soon as there is.
- It is optional too: leave the field empty, or don't make the helper.

### Alarms from other apps

Below your own alarms, the list shows the alarms that other apps have set, such as the clock that came with the phone
or a sleep tracker. Tap the house of one if Home Assistant should know about it. The sensor in the settings then has
whichever rings first: an alarm of yours that is for Home Assistant, or one from that app.

<img src="docs/other-apps.png" width="250" alt="Below the own alarms, an alarm of another app with a green house">

- The house is for the app and not for the single alarm, because Android doesn't tell them apart. It starts off for
  every app, and the choice is remembered for all later alarms from that app.
- Android only shows one alarm to other apps: the next one on the phone. An alarm that comes after it is hidden, also
  when the next one is from this app. So the app remembers the last alarm it saw from each app, until its time has
  passed or it is clear that it is gone. While it is hidden it says **if it is still on**, as nobody can know.
- An app that has had an alarm stays in the list, with **no known alarm** until it has one again.
- An alarm that was never the next one can't be in the list. Android shows it as soon as those before it have rung or
  are turned off, and so before it rings.
- The time is what the other app tells Android, and not every clock is exact there. Those of Samsung and Xiaomi have been
  reported to be off: Samsung's by 5 minutes too early, Xiaomi's by an hour. If Home Assistant has the wrong time for
  such an alarm, set it in this app instead, or in another clock such as Google's.
- When such an alarm rings, the sensor keeps its time for 10 seconds more, as for your own.
- Tap the alarm to open the app it is from. It can't be changed, turned off or skipped from here, and not by Home
  Assistant either: a skip sensor with its time does nothing, and the log says so.
- Some apps that aren't clocks set alarms too, for example for a bedtime or a reminder. Leave their house off.
- **Another app** is one that Android doesn't name. If you see it, please
  [tell which app it is](https://github.com/Johboh/alarm-clock/issues), so that it can be added.

## Always on time

- Every alarm is set with `AlarmManager.setAlarmClock`, the one kind of alarm that Android never delays or groups,
  also while the phone sleeps. Android shows it as the next alarm on the lock screen.
- The alarms are set again after a restart, an update, and a change of the clock or the time zone. They ring after a
  restart even before you unlock the phone. Home Assistant is told as soon as you have unlocked it: until then Android
  keeps the address and the token locked.
- If the chosen sound can't be played, the phone's alarm sound is used, and if that fails too, a beep in the app. The
  beep is also what you hear if the phone was restarted and not unlocked yet, unless you chose a sound for the alarm.
- An alarm whose time passed while the phone was off rings when it starts, if that is within 30 minutes. If not, a
  notification says that it was missed. The same goes for a snooze, and for an alarm that was ringing when the phone
  went off: it rings again.

What no app can do anything about: a phone that is off doesn't ring, and neither does an app after **Force stop** in
Android's settings, until you open it again.

## Log

**Settings > Log** tells what happened in the last 14 days, to find out why an alarm was missed or a sensor was wrong:

- Alarms: every change and the time that Android was told, when each rang and how late, at which volume, and how it
  ended. Also those that were missed.
- Home Assistant: every time that was sent or looked up, what went wrong, how long it took, over which network, and
  what was skipped.
- App: restarts of the phone, updates, a new clock or time zone, why Android ended the app, such as a forced stop, and
  the settings of the phone that are in the way of the alarms.

It can show only the problems. The log stays on the phone, is not part of the backup, and never has the token in it.

## Backup

The alarms, their sounds and the settings are part of Android's own backup, and move along when you set up a new
phone. Because the token for Home Assistant is one of the settings, the backup in your Google account needs a screen
lock, with which Android encrypts it. Sound files larger than 2 MB are not in that one: such an alarm rings with the
phone's alarm sound.

**On the new phone, open the app once.** Android lets no app set alarms before that. Turn off the alarms on the old
phone, if you keep it: both would ring, and both would set the sensor.

## Permissions and settings

The main screen shows a warning, with a button to fix it, for anything that can stop an alarm:

| What | Why |
| --- | --- |
| Notifications | Snooze and Dismiss are in one. |
| Full screen notifications (Android 14+) | To show the alarm on the lock screen. Not needed if you turned that off in the settings. |
| Alarms & reminders (Android 12) | To ring at the exact time. Later versions always allow it for this app. |
| No battery optimization | Some phones stop apps to save battery, and their alarms with them. It also delays what is sent to Home Assistant. |
| "Pause app activity if unused" off (Android 12+) | Android otherwise stops apps that haven't been opened for a few months. |
| Alarm volume | At zero, alarms are silent. |
| Do not disturb, not on "total silence" | It silences alarms too. |
| Local network access (Android 17+) | To reach Home Assistant at home. Only asked for when an alarm needs it. |

## Privacy

The app talks to your Home Assistant, and to GitHub to look for updates. Nothing else. The token stays on the phone, and in
its encrypted backup. There is no account, and there are no ads and no analytics. See the [privacy policy](PRIVACY.md).

## Requirements

Android 11 (API 30) or later. Built for Android 17 (API 37).

## Building

Requires JDK 17 or later (Android Studio's bundled JDK works) and the Android SDK with API 37.2.

```sh
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest    # unit tests
./gradlew bundlePlay           # for Google Play: without the updater
```

Debug builds install as `dev.johboh.alarmclock.debug`, so they can sit next to a release build.

## Releasing

The version comes from git. The commit with the tag `v0.5.0` is version 0.5.0, and seven commits later it is
`0.5.0-dev.7`. A copy without the tags is version 0.0.0.

**Beta:** every push to `main` is tested, and then signed and put in the
[pre-release `beta`](https://github.com/Johboh/alarm-clock/releases/tag/beta). That needs a change to the app, and a
line about it under `Unreleased` in [CHANGELOG.md](CHANGELOG.md). The app shows those lines when it offers the update.

**Release:**

1. Move what is under `Unreleased` in the changelog to the new version, commit and push.
2. Push a tag with that version: `git tag v0.5.1 && git push origin v0.5.1`. Or make a release with a new tag on
   GitHub.

GitHub then runs the tests, builds and signs the APK, and adds it to the release of that tag.

**Google Play:** a beta also goes to the internal test there, and a release to production, once Google has reviewed it.
That is a build of its own (`bundlePlay`), as Google Play updates its apps itself. A beta is left out while Google
reviews a release, because it would end that review.

The signing key is in the secrets of the GitHub environment `release`, which only `main` and tags starting with `v`
can use, and only the step that signs gets it:
`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD`. For Google Play there are also
`PLAY_UPLOAD_KEYSTORE_BASE64` and `PLAY_UPLOAD_PASSWORD`, a key that is only for uploading, and `PLAY_SERVICE_ACCOUNT`, the
JSON key of a Google service account that may publish the app. To sign a build on your own computer, put
`storeFile`, `storePassword`, `keyAlias` and `keyPassword` in a file `keystore.properties` in this folder; git ignores it.

## Licence

[GNU Affero General Public License 3.0](LICENSE). Parts made by others are listed in
[THIRD_PARTY.md](THIRD_PARTY.md).
