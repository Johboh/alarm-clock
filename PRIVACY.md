# Privacy policy of HAlarm Clock

This is the privacy policy of the Android app HAlarm Clock, made by [Johboh](https://github.com/Johboh). It was last
changed on 27 December 2026.

**In short:** the app has no accounts, no ads and no analytics. Nothing you do in it is sent to the maker of the app.
It only sends the times of your alarms to your own Home Assistant, and only if you set that up.

## What stays on your phone

- Your alarms, with their names, times and sounds, and your settings.
- The address of your Home Assistant and the access token, if you fill them in. They are kept in the app's own storage,
  which other apps can't read.
- The alarms of other apps: Android tells the app when the next alarm on your phone rings, and which app set it. The
  app shows this in the list.
- A log of what your alarms have done and what was sent to Home Assistant. Entries are deleted after 14 days.

## What is sent, and where

**To your own Home Assistant**, if you set up the connection:

- When your next alarm rings, for alarms where you turned on **Tell Home Assistant about this alarm**. Alarms of
  another app are included only if you turn on the house for that app.
- Which alarm was skipped, as its time.
- The access token, so that Home Assistant accepts the request.

The app also reads the date and time sensors that you chose there. The names of your alarms are not sent. What Home
Assistant does with the times is up to you, as it is your own installation. If its address starts with `https://`, the
connection is encrypted. With `http://` it is not, and the app warns you if that address is outside your home network.

**To GitHub**, only by the version of the app that you download from GitHub: it looks there for a newer version, and
downloads it if you want it. As with any website, GitHub then sees your IP address
([GitHub's privacy statement](https://docs.github.com/en/site-policy/privacy-policies/github-general-privacy-statement)).
You can turn this off in the settings. The version from Google Play doesn't do this.

Nothing is sold, and nothing is shared with anyone else.

## Backup

If backup is turned on in Android, your alarms, their sounds, your settings and the connection to Home Assistant,
including the token, are part of the backup of your phone in your Google account. That is only done if the backup is
encrypted with your screen lock. They are also copied if you move to a new phone. The maker of the app has no access
to either.

## Deleting your data

Uninstall the app, or clear its storage in Android's settings, and everything it keeps on the phone is gone. The times
in Home Assistant stay in the sensors there, where you can change or delete them. You can delete the backup in the
settings of your Google account.

## Children

The app is not made for children in particular. The maker of the app gets no data from anyone.

## Questions and changes

For questions about privacy, [open an issue on GitHub](https://github.com/Johboh/alarm-clock/issues). Issues are
public, so leave out anything private. If this policy changes, the new text is on this page, and
[its history](https://github.com/Johboh/alarm-clock/commits/main/PRIVACY.md) shows what changed.
