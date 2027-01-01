# Family Assistant for Android

[Русский](README.ru.md)

Family budget from bank notifications, tasks from the messages you choose, a shopping list and document expiry dates. Everything stays on the phone. **The app has no internet permission.** No server, no account, no ads, no AI.

**Version 0.7.2** · [Download the APK](apk/family-assistant-0.7.2.apk) (open the file page and press the download button) · SHA-256:

```
41f8817ac893e39b3f5850abb3319d3e1d1db8a6c8af08b735e2c4c58d99e846
```

## Screenshots

All names and amounts are invented. Taken on a computer from the app's own screen and logic, not on a phone.

| To-do | Shopping | Expenses |
|---|---|---|
| <img src="docs/screens/en-todo.png" width="240" alt="To-do"> | <img src="docs/screens/en-shopping.png" width="240" alt="Shopping"> | <img src="docs/screens/en-expenses.png" width="240" alt="Expenses"> |
| Debts | Documents | More |
| <img src="docs/screens/en-debts.png" width="240" alt="Debts"> | <img src="docs/screens/en-documents.png" width="240" alt="Documents"> | <img src="docs/screens/en-more.png" width="240" alt="More"> |

## What it does

- **Expenses.** Reads notifications of the bank (or SMS) app you pick and records amounts using a template you make from a real message. Card → person. Add by hand too, in any currency, with a category and a comment. Optional monthly limits, spent and left.
- **To-do.** Today, tomorrow, this week, next week, this month, a date or none. Add by hand, or let messages from chosen apps and contacts *propose* them (WhatsApp, Telegram, mail…). Nothing becomes a task until you confirm it. The due date can go into the phone's calendar.
- **Shopping list** with quantity and unit, grouped by department (guessed from the name, changeable), in your own department order (**✎ Aisles**). Tap the pencil to edit an item.
- **Documents**: expiry dates of passports, visas, insurance.
- **Receipts.** Photograph a receipt or pick a picture and attach it to an expense. The amount is typed by you.
- **Weekly and monthly summary** by category.
- **Debts**: what you owe and what you are owed, partial repayments, optional calendar reminder. Records only; not sent to the second phone.
- **Voice input** for shopping and to-dos. Several items said in one breath are split into separate lines, with an undo button (the splitting is tuned for Russian).
- **Second phone (optional).** Shopping list, budget limits and records marked "shared" go into a passphrase-encrypted file you send yourself.
- English and Russian.

## Install

Android 10 or newer. iPhone is not supported: iOS does not let apps read other apps' notifications.

1. Download the APK above to the phone and open it. Allow installing from this source when asked.
2. **Play Protect may block it.** In some countries Google automatically blocks sideloaded apps that ask for notification access ([Google's description](https://developers.google.com/android/play-protect/warning-dev-guidance)). Installing then needs Play Protect to be paused (Play Store → profile → Play Protect → settings). Turn it back on afterwards. Do this only if you trust the APK, best one you built yourself.
3. Open the app → **More** → **Open the access setting** → switch Family Assistant on.
4. Switch greyed out? **App settings in the system** → ⋮ → **Allow restricted settings**, then repeat step 3.
5. Xiaomi / HyperOS (and other aggressive battery savers): in the app settings turn **Autostart** on and set battery saver to **No restrictions**, otherwise reading stops after a while.
6. **Add a source**: choose the app, then a contact/sender name, words or card digits.
7. When the first bank message arrives it appears under **Expenses → Not recognized** → **Make a template** → replace the changing parts with `{amount}`, `{currency}`, `{merchant}`, `{card}`, `{date}`, `{time}`, `{balance}`, `{any}`.

Invented example: `Purchase USD 23.45 with card *1111 at GREEN MARKET on 15.01.2027 18:02` becomes
`Purchase {currency} {amount} with card *{card} at {merchant} on {date} {time}`.
Advanced: a template starting with `re:` is a regular expression with named groups.

## Privacy: what you can check, and the limits

| Claim | How to check |
|---|---|
| The app cannot open a network connection | System settings → app → permissions; or `aapt2 dump permissions family-assistant.apk`: no `INTERNET` |
| Only picked apps are read | `Listener.java`: everything else returns before the text is read |
| Messages that match no source are not stored or logged | `Core.receive`, and there are no log calls in the code |
| Data is encrypted on the phone | `Vault.java`: AES-256-GCM, key in Android Keystore |
| No system backup; no screenshots or preview in recent apps (unless you allow screenshots under **More**) | `AndroidManifest.xml`, `MainActivity.java` |

Be aware:

- Android's notification access lets an app see **all** notifications. The filtering is done by this app's code, so it rests on that code (which you can read and build).
- The fingerprint lock protects the screen of the app. The encryption protects the data file. Neither helps against a rooted or infected phone, or someone who can unlock your phone.
- A proposed task keeps the message text until you accept or reject it. After accepting, the title you confirmed remains (by default it is the message text). Unrecognized bank messages are kept (up to 30) until you make a template or delete them.
- Calendar: if the chosen calendar belongs to a Google or other account, that provider syncs and sees the events.
- "Download my data" writes an **unencrypted** file, without receipt photos.
- Voice input uses the phone's speech service (usually Google): the audio may be sent to its servers. Don't use the microphone button if that matters.
- A receipt photo is taken by your camera app, which may keep or sync its own copy. The app's copy is stored encrypted; while the camera is working, the shot sits unencrypted in the app's private cache and is then removed.
- The shared file is only as strong as its passphrase.
- Keyboards and the system itself see what you type and what arrives in notifications; this app cannot control that.
- Voice asks for offline recognition, but the speech service decides.
- Only the latest 50 repaid debts are kept (20 shown).
- Lost phone or uninstall = data gone. There is no recovery.

## Not tested on a phone

Everything was checked on a computer only (logic tests and the screen in a desktop browser). Nothing has been verified on a real device: installing and updating, reading notifications, fingerprint, camera, microphone, calendar, file export and import. The code was reviewed by AI, not by a professional security auditor.

## Not yet

Google Tasks, automatic exchange between phones ([plan](docs/sync-plan.md)), repeating tasks, expiry notifications. Deleting a task on one phone does not remove the calendar event on the other.

## Build

No Gradle. You need JDK 17+, `aapt2`, `zipalign`, `apksigner` (Debian/Ubuntu: `apt install aapt zipalign apksigner`), and a folder `SDK` with `android.jar` (API 34), `r8.jar` and `stubs/java/lang/invoke/LambdaMetafactory.class` (a one-method stub so `javac` accepts lambdas against `android.jar`).

```bash
head -c 24 /dev/urandom | base64 > ~/fa-pass.txt
SDK=~/sdk KEYSTORE=~/fa.jks PASSFILE=~/fa-pass.txt ./build.sh
```

Keep the key outside the repository. Updates must be signed with the same key.

Tests (need `org.json` as `json.jar`):

```bash
javac -cp json.jar -d /tmp/t src/io/github/semperfoderis/familyassistant/{Core,Parser,Sealed,Speech}.java test/*.java
java -cp /tmp/t:json.jar CoreTest
java -cp /tmp/t:json.jar SpeechTest
java -cp /tmp/t:json.jar DictTest test/products.tsv test/holdout.tsv
```

The app and this repository were written with the help of Claude (AI).

MIT license, © semper_foderis.
