# Keyword Guard (Android)

An accountability app for **your own phone**. When you type, paste or select one of your keywords in any app (Chrome, Brave, YouTube, Reddit, Instagram, WhatsApp…), it asks Claude whether the text is really a concern. If it is, it alerts the contacts you approved by **Telegram** and **SMS**.

- Password fields are skipped.
- Typed text is checked in memory and never saved. Only the short text around a keyword (up to 400 characters) goes to the AI.
- If someone turns monitoring off in settings, your contacts get an alert (best effort).
- With uninstall protection on, the app can't be uninstalled, force-stopped or reset without your contacts getting a text first.

---

## 1. Build and install

1. Install **Android Studio** from https://developer.android.com/studio.
2. In Android Studio: **File → Open** and choose the `KeywordGuard` folder. Wait for "Gradle sync" to finish (a few minutes the first time). If it offers to install a missing SDK, click yes.
3. Optional check: open `app/src/test/.../KeywordMatcherTest.kt` and click the green ▶ next to the class name to run the keyword-matching tests.
4. On your phone, turn on Developer options and USB debugging:
   - Settings → About phone → tap **Build number** 7 times.
   - Settings → System → Developer options → turn on **USB debugging**.
5. Connect the phone by USB. Accept the "Allow USB debugging?" prompt on the phone, pick your phone at the top of Android Studio and press **Run ▶**.

Without Android Studio: a built APK is at `app/build/outputs/apk/debug/app-debug.apk` (rebuild with `./gradlew assembleDebug`). Copy it to the phone and open it, or run `adb install -r app/build/outputs/apk/debug/app-debug.apk`. Android will warn about installing from an unknown source; allow it for this app.

## 2. Set up Telegram alerts

1. In Telegram, open **@BotFather**, send `/newbot` and follow the prompts. It gives you a **bot token** like `123456789:AAE…`.
2. Ask each contact to search for your bot's username in Telegram and press **Start**.
3. In Keyword Guard, paste the token and tap **Find on Telegram**. Tick the people you approve and tap **Save**. (Telegram only lists messages from the last 24 hours, so do this soon after they press Start.)

## 3. Set up SMS alerts

Tap **Add for SMS** to pick someone from your contacts, or type a number with its country code (`+15551234567`) and tap **+**. Allow the SMS permission when asked. Your normal carrier SMS rates apply.

## 4. Set up the AI check

1. Create an API key at https://console.anthropic.com (API Keys) and paste it into the app.
2. In "Describe what you want to be held accountable for", write a sentence or two, e.g. *"I'm trying to stop online gambling and sports betting."* This is how the AI tells "bet365 login" apart from "I bet it rains".
3. The model defaults to `claude-opus-5-5`, which costs roughly a cent per check. Checks only happen when a keyword actually matches. You can type `claude-haiku-5-5` in the Model field for a much cheaper and faster check.
4. In **Try it**, type a sample sentence and tap **Check text**. Nothing is sent to your contacts.

If the AI can't be reached (no internet, bad key), the alert is sent anyway unless you turn off **Alert anyway if the AI can’t be reached**.

## 5. Turn monitoring on

1. In the app, tap **Turn on monitoring** → **Downloaded apps / Installed services** → **Keyword Guard** → turn it on.
2. **Android 13 or newer:** if the switch is greyed out ("Restricted setting"), go to Settings → Apps → Keyword Guard → **⋮** (top right) → **Allow restricted settings**, then try again.
3. Tap **Keep it running in the background** and allow it. On Samsung, Xiaomi, OnePlus and similar phones, also set the app's battery usage to **Unrestricted**, or the phone may stop it.
4. Go back to the app. The lamp at the top should glow amber and say **Watching quietly**. Tap **Send test alert**.

## Custom alert message

Under **Alert message**, write what your contacts receive. Tap a detail button to insert it where the cursor is:

| Button | Inserts | Example |
|---|---|---|
| Your name | `{name}` | Alex |
| Keyword | `{keyword}` | casino |
| App | `{app}` | Chrome |
| How | `{how}` | typed or pasted |
| Time | `{time}` | Dec 11, 2026 11:02 AM |
| AI reason | `{reason}` | Searching casino bonuses fits your goal… |
| Typed text | `{text}` | best online casino bonus |

A line is left out when all its details are empty. For example, `AI: {reason}` disappears when the AI check is off, and `Text: “{text}”` disappears when **Include the text around the keyword** is off. The preview below the box shows what a message will look like. **Reset to default** brings back the original wording.

## Settings lock (PIN)

Under **Settings lock**, tap **Set a PIN** (4 to 8 digits). Once it's set:

- **Keywords are hidden:** "What to watch for" shows only "3 keywords hidden". Tap **Show** and enter the PIN to see them. Keywords in Recent activity show as “•••” while locked.
- **Needs the PIN:** seeing or removing keywords, removing contacts, changing any setting or the alert message, and changing or removing the PIN.
- **Never needs the PIN:** adding keywords or contacts, since that only makes monitoring stricter.
- **Unlocking:** tap **Unlock** in the banner at the top, or just tap any greyed-out setting and it asks for the PIN. Settings lock again after 5 minutes, or as soon as you leave the app.
- **Wrong PINs:** after 3 wrong tries you have to wait 30 seconds, and the wait doubles every 3 more tries (up to 10 minutes). Your contacts get a text after every 3 wrong tries, unless you turn that off.
- **Removals:** your contacts get a text when a keyword, a contact or the PIN is removed. A removed contact gets that message too. Turning either of these alerts off also sends your contacts a text.
- **Forgotten PIN:** there's no way to reset it inside the app. Clear the app's storage (Settings → Apps → Keyword Guard → Storage & cache → Clear storage), which also erases your keywords and contacts, then set it up again. If uninstall protection is on, turn it off first (see below). That texts your contacts.

The PIN is stored only as a salted hash on the phone. The PIN protects the app's own settings. It can't stop someone from turning monitoring off in Android's settings, but doing that still alerts your contacts.

## Places (only watch at home and other familiar places)

Under **Places**, tap **Add a place** while you're there. It fills in where you are now; you can also paste a spot from Google Maps (long-press it, copy the numbers). Pick how big it is (100 to 1000 m; 200 m or more works best). Then turn on **Only watch at my places**.

- **At one of your places:** Keyword Guard watches as usual. The header says "Watching at Home".
- **Away from all of them:** monitoring switches fully off, so GPay and other payment apps work. The header says **Off while you're out**, and a quiet notification stays up. Your contacts don't get the "monitoring turned off" text for this.
- **Back at a place:** monitoring switches back on by itself within a few seconds of the phone noticing (see the one-time setup below). Without that setup, you get a **You're back at Home** notification: turn monitoring on within 10 minutes, or your contacts get *"Keyword Guard: [name] got back to Home at 6:10 PM but hasn't turned monitoring back on."*
- **Can't tell where you are** (location switched off, permission removed): it counts as being at a place, so monitoring comes back on. Only a confirmed "away from every place" switches it off.

**One-time setup so monitoring turns back on by itself.** Android only lets an app switch its own accessibility access back on with a permission you grant over USB. With USB debugging on and the phone connected (the same as for installing), run:

```bash
adb shell pm grant com.keywordguard.app android.permission.WRITE_SECURE_SETTINGS
```

The Places section shows this command with a **Copy command** button until it's done. The grant survives restarts and app updates; redo it only after uninstalling and reinstalling. Switching monitoring off yourself at one of your places still texts your contacts, as before.

Setup on the OnePlus 12R: allow location, then choose **Allow all the time** on the page Android opens. Keep battery use **Unrestricted**. Arriving and leaving are usually noticed within 1 to 5 minutes, using the phone's own geofencing (very little battery). Your location stays on the phone.

Turning **Only watch at my places** on, or removing a place, needs the PIN and texts your contacts (when change alerts are on). Adding a place doesn't, because it only makes Keyword Guard watch in more places.

## Pause for payment (GPay, IRCTC, bank apps)

GPay, IRCTC and most UPI and bank apps refuse to work while an app like Keyword Guard has accessibility access switched on.

**Once:** under **Pause for payment**, tap **Add payment app** and tick the apps you pay or book tickets with (payment, bank and ticket apps are marked, and there's a search box). Adding apps is free. Removing one needs the PIN and texts your contacts (when change alerts are on). Then tap **Allow usage access** and switch it on for Keyword Guard. That's how it sees which app is open while monitoring is off.

**Home-screen shortcuts (easiest):** tap the house next to an app under **Pause for payment**, then **Add to home screen**. You get an icon like **⏸ IRCTC** with a small pause badge. Tapping it switches monitoring off first and then opens IRCTC, so it works even for apps like GPay that check the moment they open. If monitoring is already off, it just opens the app. Removing an app from the list greys out its shortcut.

**Or:** tap **Pause for payment** at the top of Keyword Guard and pick the app. Monitoring switches off and the app opens.

**Optional pop-up:** turn on **Ask to pause when I open one of these apps** to get a *Pause monitoring for IRCTC?* card when you open one of them normally while monitoring is on. It shows up a moment after the app opens, so it only helps apps that check at the payment step, and you may need to reopen the app after pausing. It's off unless you turn it on.

- **While you're in any of your payment apps** (IRCTC → GPay → your bank app and back), monitoring stays off with **no time limit**. The notification says "Paused for IRCTC". A locked screen counts as still paying.
- **Once you've been somewhere else for 15 seconds** (home screen, Chrome, YouTube…), monitoring switches back on by itself (with the USB permission from **Places**). Without it, you're asked to turn it on within 10 minutes, or your contacts get a text.
- Recent activity then shows "Paused for IRCTC for 23 min".

**Time limits** apply only to **Just pause for 5 minutes** (in the same list, 5 minutes), or if Keyword Guard can't see which app is open (Usage access switched off, 10 minutes). Then, if monitoring isn't back on in time, your contacts get *"Keyword Guard: [name] paused monitoring for a payment in IRCTC at 2:30 PM and hasn't turned it back on."*

**Texts to contacts:** turn on **Text my contacts every time I pause** if you'd rather they always know, and **Text my contacts if a pause lasts over 30 minutes** for long bookings. Turning either off needs the PIN.

If a payment app still says to turn accessibility off, it was probably already open from before. Swipe it away in recent apps, then pause again. Keyword Guard can't close other apps for you.

## Uninstall protection

Under **Settings lock → Uninstall protection**, tap **Turn on** and then **Activate this device admin app**. While it's on:

- **Uninstall** in Settings leads to a "Deactivate & uninstall" screen. Deactivating texts your contacts *before* Android asks "Uninstall this app?".
- **Force stop** and **Clear storage** are greyed out in Settings → Apps → Keyword Guard.
- **Archive** does nothing.
- **Updating** the app (Run ▶ in Android Studio, or `adb install -r`) still works.

To turn it off, tap **Turn off** in the app (needs the PIN when one is set), or go to Settings → Security & privacy → More security settings → **Device admin apps** → Keyword Guard. Either way your contacts get a text: *"Keyword Guard: [name] switched off uninstall protection…"*. The log shows whether it was sent.

What it can't stop: a **factory reset** of the phone, and someone with a computer and USB debugging on running `adb shell pm clear`. If you're worried about the second, turn USB debugging off when you're done installing.

The off-text goes out by SMS first, because Android hands it to the phone's messaging service straight away. If there's no signal at that moment, it may not arrive. Telegram is tried after that and needs internet.

---

## What it catches, and what it can't

| Situation | Caught? |
|---|---|
| Typing in search boxes, address bars, chats and comments in almost any app | ✅ |
| Pasting text into any text field | ✅ |
| Selecting text (e.g. before copying) in text fields and many apps | ✅ in most apps |
| Fancy-font or spaced-out tricks like `𝗯𝗲𝘁`, `ｂｅｔ`, `free-money` | ✅ |
| Copying text **without pasting it** anywhere | ⚠️ Usually not. Android 10+ blocks background apps from reading the clipboard. |
| Selecting text inside web pages in Chrome/Brave | ⚠️ Depends on the site. Typing on websites is caught. |
| Voice typing | ✅ (the words land in the text field) |
| Apps that draw their own text (some games) | ❌ |
| Another keyboard, private/incognito tabs | ✅ (Android still reports the text field) |

**It can be switched off.** You can always turn off your own monitoring. Turning it off in Accessibility settings sends your contacts an alert. With uninstall protection on, so does every route to uninstalling, force-stopping or clearing the app. Without it, those send nothing, because Android gives the app no chance to react. A factory reset never sends anything, so your contacts can treat a long silence as a sign to check in.

## Settings reference

- **Keywords:** add each one as a chip (or several at once, separated by commas). Case-insensitive, whole words. `gambl*` matches word starts. Phrases like `online betting` also match `online-betting`.
- **Seconds after I stop typing:** how long it waits before checking, so you can fix a typo first (default 5, 2 to 15). If you edit the keyword out within that time, no alert is sent. If the box is emptied (you sent the message or ran the search), it checks right away. Changing this needs the PIN.
- **Minutes before the same keyword alerts again:** stops one search from sending ten alerts (default 10).
- **Include the text around the keyword:** turn this off if you'd rather contacts only see the keyword and app name.
- **Recent activity:** the last 5 things that happened: alerts (keyword, app, sent or skipped by the AI), pauses, PIN and setting changes, and monitoring switched on or off. A repeat of the line just before it isn't added, and Android restarting the app in the background isn't logged. The typed text is never shown here.

## Files

- `KeywordMonitorService.kt`: reads text events from other apps, waits for typing to pause, applies the cooldown.
- `KeywordMatcher.kt`: keyword matching and normalization (unit-tested).
- `AiChecker.kt`: the Claude check (official Anthropic Java SDK).
- `AlertSender.kt`: Telegram Bot API and SMS.
- `SmsSplitter.kt`: splits long texts into SMS parts when Android won't do it for the app (unit-tested).
- `Places.kt`: places, geofences, and switching monitoring off while you're away from all of them and back on when you return.
- `Pause.kt`: pause for payment, the 10-minute limit and its reminder notification.
- `PauseWatchService.kt`: during a pause for a chosen app, watches which app is on screen and switches monitoring back on when you leave.
- `PauseShortcuts.kt`: the home-screen shortcuts that pause monitoring and then open a payment app.
- `MonitorSwitch.kt`: switches monitoring back on by itself (needs the one-time USB permission).
- `AdminReceiver.kt`, `res/xml/device_admin.xml`: uninstall protection, and the text sent when it's turned off.
- `AlertTemplate.kt`: fills in the custom alert message (unit-tested).
- `PinHasher.kt`: PIN hashing and the wrong-try wait times (unit-tested).
- `MainActivity.kt`, `res/layout/activity_main.xml`: settings screen, message editor and settings lock.

Every setting saves as soon as you change it. There is no Save button.

The heading font is Bricolage Grotesque (SIL Open Font License, see `app/src/main/FONT-LICENSE-OFL.txt`).
