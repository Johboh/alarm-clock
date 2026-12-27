# Changelog

Every line under a version is shown in the app's update dialog, so keep them short and about the app.
Changes that are not released yet go under `## Unreleased`, at the top.

## Unreleased

- The app is now called HAlarm Clock, and its icon has the blue of Home Assistant
- Sensors are now filled in with their full name, such as input_datetime.next_alarm, and have a button to copy it. If a sensor is of the wrong type, the app tells you
- On the page for the connection to Home Assistant, you can now test the connection before you save it. If you leave without saving, or save without a test, the app asks first
- If you haven't set up Home Assistant yet, an alarm with a house now says so. The house is grey, and no longer red as if something went wrong
- In the settings, the page about the app has a link to the privacy policy

## 0.5.1

- If an alarm couldn't be sent to Home Assistant, the app now tries again as soon as your phone gets another connection, such as the Wi-Fi at home, mobile data or a VPN

## 0.5.0

- You can choose in the settings to get betas: versions with new changes, before they are released
- When you turn off an alarm in another app, its time goes away at once. The app stays in the list, without an alarm
- The settings are now in groups, with separate pages for how alarms ring, and for updates

## 0.4.0

- The list now also shows alarms from other apps on your phone, such as the clock that came with it. Tap the house if Home Assistant should know about the alarms from that app
- The sensor in Home Assistant then has whichever alarm rings first, yours or the other app's
- Android only shows the next alarm on the phone, so the app remembers those it has seen, and says if one may have changed

## 0.3.0

- When you snooze an alarm, Home Assistant now gets the time at which it rings again. While an alarm rings, Home Assistant keeps its time until you dismiss it
- Home Assistant can end a snooze: set input_datetime.skip_alarm_at to the time at which the alarm rings again
- An alarm that was ringing when the phone was restarted now rings again
- With headphones connected, you can choose if you also want to hear the alarm from the phone's speaker, or only in the headphones
- You can now choose in the settings whether alarms vibrate, and still choose something else for a single alarm
- You can choose if a ringing alarm fills the lock screen, or only shows a notification there
- You can turn off the notification that tells you when Home Assistant has skipped an alarm
- The texts in the app are clearer and use fuller sentences

## 0.2.0

- Home Assistant now skips the alarm at an exact time, never by mistake the one after it. New: a sensor for it, input_datetime.skip_alarm_at, instead of the skip button. Automations that pressed the button have to set that time now, see the README
- When an alarm is skipped, the sensor always has the next one at once, and a new one, input_datetime.skipped_alarm, has what was skipped: Home Assistant decides what to do about it. This replaces the setting Skip in the sensor at once
- A log, under Settings: when alarms were set and rang, every contact with Home Assistant, and why the app was stopped
- The house of an alarm is green when Home Assistant has it as the next alarm, yellow when it has another time, and red without contact. Tap it for the sensor and the log
- The app looks if Home Assistant still has the right time, and puts it right if not
- A link to the project on GitHub in the settings

## 0.1.1

- Home Assistant can skip the next alarm, for example when you are already up. See Skip button in the settings
- A house shows which alarms are for Home Assistant. Tap it to see the sensor
- Dark mode: as the phone, on or off

## 0.1.0

- The first release: an alarm clock that can set a date and time sensor in Home Assistant to the next alarm
- Skip the next time of an alarm, in the list or from the notification in the last hour before it
