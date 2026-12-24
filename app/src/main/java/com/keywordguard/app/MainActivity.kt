package com.keywordguard.app

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.res.Configuration
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.ContactsContract
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.EditorInfo
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.NestedScrollView
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

/** Settings screen. Every change saves immediately. */
class MainActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs

    private lateinit var scroll: NestedScrollView
    private lateinit var header: LinearLayout
    private lateinit var lampGlow: View
    private lateinit var lampRing: FrameLayout
    private lateinit var lampIcon: ImageView
    private lateinit var statusTitle: TextView
    private lateinit var statusDetail: TextView
    private lateinit var btnTurnOn: MaterialButton
    private lateinit var btnAccessibility: MaterialButton
    private lateinit var btnBattery: MaterialButton
    private lateinit var btnPause: MaterialButton

    private lateinit var keywordChips: ChipGroup
    private lateinit var keywordsEmpty: TextView
    private lateinit var keywordInputLayout: TextInputLayout
    private lateinit var keywordInput: TextInputEditText

    private lateinit var contactList: LinearLayout
    private lateinit var phoneInputLayout: TextInputLayout
    private lateinit var phoneInput: TextInputEditText

    private lateinit var placeList: LinearLayout
    private lateinit var placesStatus: TextView

    private lateinit var cooldownLabel: TextView
    private lateinit var logList: LinearLayout

    private var pulse: ValueAnimator? = null

    // ---- settings lock state ----
    private val main = Handler(Looper.getMainLooper())
    private var unlockedUntil = 0L
    private val relock = Runnable { lockNow() }
    /** Controls that need the PIN to change. Filled in onCreate. */
    private val lockedViews = mutableListOf<View>()
    private lateinit var templateInput: TextInputEditText
    private lateinit var templatePreview: TextView
    private lateinit var placeholderChips: ChipGroup

    private val pickContact = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (result.resultCode == RESULT_OK && uri != null) addPickedContact(uri)
    }

    private val addAdmin = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        refreshAdmin()
    }

    private val askNotificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) snack("Without notifications, you won’t get the reminder to turn monitoring back on after a payment.")
    }

    /** What to do once location permission comes back. */
    private var afterLocation: (() -> Unit)? = null

    private val askLocationPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (Places.hasForegroundPermission(this)) afterLocation?.invoke()
        else snack("Without location, Keyword Guard can’t tell when you’re at your places.")
        afterLocation = null
    }

    private val askBackgroundLocation = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (prefs.placesOnly) Places.register(this)
        refreshStatus()
    }

    private val askSmsPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) snack("Without SMS permission, alerts go to Telegram only.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // The header is always dark ink, so status bar icons stay light in both themes.
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)

        scroll = findViewById(R.id.scroll)
        header = findViewById(R.id.header)
        lampGlow = findViewById(R.id.lampGlow)
        lampRing = findViewById(R.id.lampRing)
        lampIcon = findViewById(R.id.lampIcon)
        statusTitle = findViewById(R.id.statusTitle)
        statusDetail = findViewById(R.id.statusDetail)
        btnTurnOn = findViewById(R.id.btnTurnOn)
        btnAccessibility = findViewById(R.id.btnAccessibility)
        btnBattery = findViewById(R.id.btnBattery)
        btnPause = findViewById(R.id.btnPause)
        keywordChips = findViewById(R.id.keywordChips)
        keywordsEmpty = findViewById(R.id.keywordsEmpty)
        keywordInputLayout = findViewById(R.id.keywordInputLayout)
        keywordInput = findViewById(R.id.keywordInput)
        contactList = findViewById(R.id.contactList)
        phoneInputLayout = findViewById(R.id.phoneInputLayout)
        phoneInput = findViewById(R.id.phoneInput)
        placeList = findViewById(R.id.placeList)
        placesStatus = findViewById(R.id.placesStatus)
        cooldownLabel = findViewById(R.id.cooldownLabel)
        logList = findViewById(R.id.logList)

        applyInsets()
        bindHeader()
        bindKeywords()
        bindContacts()
        bindPlaces()
        bindPayments()
        bindAiAndSettings()
        bindTests()
        bindTemplate()
        bindLock()
        applyLock()
    }

    override fun onResume() {
        super.onResume()
        Places.onChanged = { refreshStatus() }
        refreshStatus()
        renderLog()
        refreshAdmin()
    }

    override fun onStop() {
        super.onStop()
        // Leaving the app locks the settings again.
        if (prefs.hasPin && unlockedUntil != 0L) lockNow()
    }

    override fun onPause() {
        super.onPause()
        Places.onChanged = null
        pulse?.cancel()
        pulse = null
    }

    // ---- layout plumbing ----------------------------------------------------------------------

    private fun applyInsets() {
        val content = findViewById<LinearLayout>(R.id.content)
        val scrim = findViewById<View>(R.id.statusScrim)
        val headerTop = header.paddingTop
        val contentBottom = content.paddingBottom
        var statusBarHeight = 0
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            statusBarHeight = bars.top
            header.updatePadding(top = headerTop + bars.top)
            content.updatePadding(bottom = contentBottom + bars.bottom)
            scrim.layoutParams = scrim.layoutParams.apply { height = bars.top }
            insets
        }

        // Once the dark header has scrolled away, put a backdrop behind the status bar and
        // switch its icons to dark (light theme only) so the clock stays readable.
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        var past = false
        scroll.setOnScrollChangeListener { _: NestedScrollView, _: Int, y: Int, _: Int, _: Int ->
            val nowPast = y > header.height - statusBarHeight
            if (nowPast != past) {
                past = nowPast
                scrim.animate().alpha(if (past) 0.96f else 0f).setDuration(150).start()
                bars.isAppearanceLightStatusBars = past && !night
            }
        }
    }

    // ---- header / status ----------------------------------------------------------------------

    private fun bindHeader() {
        // Straight to Keyword Guard's own switch in Accessibility settings, where the phone allows it.
        val openAccessibility = View.OnClickListener { startActivity(Pause.accessibilityIntent(this)) }
        btnTurnOn.setOnClickListener(openAccessibility)
        btnAccessibility.setOnClickListener(openAccessibility)
        btnBattery.setOnClickListener { requestBatteryExemption() }
        btnPause.setOnClickListener { pauseForPayment() }
    }

    private fun refreshStatus() {
        val on = isServiceEnabled()
        val keywordCount = prefs.keywordList().size
        val contactCount = prefs.telegramChatIds().size + prefs.smsNumbers().size

        val problems = buildList {
            if (keywordCount == 0) add("Add at least one keyword.")
            if (contactCount == 0) add("Add someone to alert.")
            if (prefs.aiEnabled && prefs.apiKey.isBlank()) add("Add an API key for the AI check, or turn it off.")
        }

        val away = Places.isAway(prefs)
        val offWhileAway = !on && away && prefs.offWhileAway
        when {
            offWhileAway -> {
                statusTitle.text = "Off while you’re out"
                statusDetail.text = "You’re away from your places, so monitoring is off and payment apps work. " +
                    if (Places.canTurnBackOn(this)) "It turns back on by itself when you’re back."
                    else "When you’re back, turn it on within ${Pause.PAUSE_MINUTES} minutes, or your contacts get a text."
            }
            on && away -> {
                statusTitle.text = "Switching off while you’re out"
                statusDetail.text = "You’re away from your places."
            }
            !on && prefs.isPaused && prefs.pauseReason == Pause.REASON_BACK -> {
                statusTitle.text = "Welcome back"
                statusDetail.text = "You’re at ${prefs.pausePlace}. Turn monitoring back on by " +
                    "${Pause.time(prefs.pauseDeadline)}, or your contacts get a text."
            }
            !on && prefs.pauseWatching -> {
                val label = Pause.appLabel(this, prefs.pauseApp)
                statusTitle.text = "Paused for $label"
                statusDetail.text = "Monitoring comes back on when you leave $label and your other payment apps."
            }
            !on && prefs.isPaused -> {
                statusTitle.text = if (prefs.pauseApp.isBlank()) "Paused for a payment" else "Paused for ${Pause.appLabel(this, prefs.pauseApp)}"
                statusDetail.text = "Turn monitoring back on by " +
                    "${Pause.time(prefs.pauseDeadline)}, or your contacts get a text."
            }
            !on -> {
                statusTitle.text = "Not watching"
                statusDetail.text = "Turn on monitoring in Accessibility settings so Keyword Guard can see what you type."
            }
            problems.isNotEmpty() -> {
                statusTitle.text = "Almost ready"
                statusDetail.text = problems.joinToString(" ")
            }
            else -> {
                statusTitle.text = "Watching quietly"
                statusDetail.text = "Looking out for ${plural(keywordCount, "keyword")}. " +
                    if (contactCount == 1) "1 person gets alerted." else "$contactCount people get alerted."
            }
        }
        setLamp(on && !away)
        btnTurnOn.isVisible = !on && !offWhileAway
        btnTurnOn.text = if (prefs.isPaused) "Turn monitoring back on" else "Turn on monitoring"
        btnAccessibility.isVisible = on
        btnPause.isVisible = on

        refreshPaymentHelp()
        val where = Places.describe(this, prefs)
        placesStatus.text = where
        placesStatus.isVisible = where != null
        val auto = Places.canTurnBackOn(this)
        findViewById<View>(R.id.placesAuto).isVisible = prefs.placesOnly
        findViewById<TextView>(R.id.placesAutoText).text = if (auto) {
            "Monitoring switches off when you leave and back on by itself when you’re back."
        } else {
            "Monitoring switches off when you leave. To have it turn back on by itself when you’re back, " +
                "connect the phone to your computer once (USB debugging on) and run this. Until then, you turn it back on."
        }
        findViewById<View>(R.id.placesAutoCommand).isVisible = !auto
        findViewById<View>(R.id.btnCopyGrant).isVisible = !auto

        val pm = getSystemService(PowerManager::class.java)
        btnBattery.isVisible = !pm.isIgnoringBatteryOptimizations(packageName)
    }

    /** The one animated element: the lamp breathes slowly while monitoring is on. */
    private fun setLamp(on: Boolean) {
        lampRing.setBackgroundResource(if (on) R.drawable.lamp_ring_on else R.drawable.lamp_ring_off)
        lampIcon.setImageResource(if (on) R.drawable.ic_shield_on else R.drawable.ic_shield_off)
        lampIcon.imageTintList = ContextCompat.getColorStateList(this, if (on) R.color.lamp else R.color.on_header_soft)
        lampGlow.isVisible = on

        if (on && pulse == null) {
            // ValueAnimator respects the system "Remove animations" setting on its own.
            pulse = ObjectAnimator.ofPropertyValuesHolder(
                lampGlow,
                PropertyValuesHolder.ofFloat(View.ALPHA, 0.55f, 1f),
                PropertyValuesHolder.ofFloat(View.SCALE_X, 0.92f, 1f),
                PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.92f, 1f),
            ).apply {
                duration = 2400
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                interpolator = AccelerateDecelerateInterpolator()
                start()
            }
        } else if (!on) {
            pulse?.cancel()
            pulse = null
        }
    }

    private fun isServiceEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?: return false
        val me = ComponentName(this, KeywordMonitorService::class.java)
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    @SuppressLint("BatteryLife")
    private fun requestBatteryExemption() {
        startActivity(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
        )
    }

    // ---- keywords -----------------------------------------------------------------------------

    private fun bindKeywords() {
        renderKeywords()
        findViewById<MaterialButton>(R.id.btnShowKeywords).setOnClickListener { askToUnlock() }
        keywordInputLayout.setEndIconOnClickListener { addKeywordsFromInput() }
        keywordInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) { addKeywordsFromInput(); true } else false
        }
    }

    private fun addKeywordsFromInput() {
        val raw = keywordInput.text?.toString().orEmpty()
        val existing = prefs.keywordList().map { it.lowercase() }.toSet()
        val new = raw.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() && it.lowercase() !in existing }
        if (new.isEmpty()) return
        prefs.keywordsText = (prefs.keywordsText.trimEnd().lines() + new).filter { it.isNotBlank() }.joinToString("\n")
        keywordInput.setText("")
        renderKeywords()
        refreshStatus()
        if (isLocked()) snack(if (new.size == 1) "Keyword added. It stays hidden until you unlock." else "${new.size} keywords added. They stay hidden until you unlock.")
    }

    private fun removeKeyword(keyword: String) {
        if (isLocked()) { askToUnlock(); return }
        notifyChange("removed the keyword “$keyword” from Keyword Guard")
        prefs.keywordsText = prefs.keywordsText.lines()
            .filterNot { it.trim().equals(keyword, ignoreCase = true) }
            .joinToString("\n")
        renderKeywords()
        refreshStatus()
        Snackbar.make(scroll, "Removed “$keyword”", Snackbar.LENGTH_LONG)
            .setAction("Undo") {
                prefs.keywordsText = (prefs.keywordsText.trimEnd().lines() + keyword).filter { it.isNotBlank() }.joinToString("\n")
                renderKeywords()
                refreshStatus()
            }
            .show()
    }

    private fun renderKeywords() {
        keywordChips.removeAllViews()
        val keywords = prefs.keywordList()
        for (kw in keywords) {
            val chip = layoutInflater.inflate(R.layout.item_keyword_chip, keywordChips, false) as Chip
            chip.text = kw
            chip.closeIconContentDescription = "Remove $kw"
            chip.isCloseIconVisible = !isLocked()
            chip.setOnCloseIconClickListener { removeKeyword(kw) }
            keywordChips.addView(chip)
        }
        // With a PIN, the list itself is private: someone holding the phone can't read what you watch for.
        val hidden = isLocked() && keywords.isNotEmpty()
        keywordChips.isVisible = keywords.isNotEmpty() && !hidden
        keywordsEmpty.isVisible = keywords.isEmpty()
        findViewById<View>(R.id.keywordsHidden).isVisible = hidden
        findViewById<TextView>(R.id.keywordsHiddenText).text = "${plural(keywords.size, "keyword")} hidden"
    }

    // ---- contacts -----------------------------------------------------------------------------

    private enum class Channel { TELEGRAM, SMS }

    private data class Contact(val channel: Channel, val value: String, val name: String)

    private fun parseContacts(text: String, channel: Channel) = text.lines()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .map { Contact(channel, it.substringBefore('#').trim(), it.substringAfter('#', "").trim()) }
        .filter { it.value.isNotEmpty() }

    private fun bindContacts() {
        renderContacts()
        findViewById<MaterialButton>(R.id.btnFindChats).setOnClickListener { findTelegramChats() }
        findViewById<MaterialButton>(R.id.btnPickContact).setOnClickListener {
            pickContact.launch(Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI))
        }
        phoneInputLayout.setEndIconOnClickListener { addTypedNumber() }
        phoneInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) { addTypedNumber(); true } else false
        }
        val token = findViewById<TextInputEditText>(R.id.telegramToken)
        token.setText(prefs.telegramToken)
        token.doAfterTextChanged { prefs.telegramToken = it.toString() }
    }

    private fun renderContacts() {
        contactList.removeAllViews()
        val contacts = parseContacts(prefs.telegramChatsText, Channel.TELEGRAM) +
            parseContacts(prefs.smsNumbersText, Channel.SMS)

        if (contacts.isEmpty()) {
            contactList.addView(TextView(this).apply {
                setTextAppearance(R.style.KG_Text_Help)
                text = "No one yet. Add someone you trust with the buttons below."
                updatePadding(top = dp(14), bottom = dp(14))
            })
            return
        }
        contacts.forEachIndexed { i, c ->
            if (i > 0) contactList.addView(View(this).apply {
                setBackgroundColor(ContextCompat.getColor(context, R.color.m_outline_variant))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
                    .apply { marginStart = dp(54) }
            })
            val row = layoutInflater.inflate(R.layout.item_contact, contactList, false)
            row.findViewById<ImageView>(R.id.contactIcon)
                .setImageResource(if (c.channel == Channel.TELEGRAM) R.drawable.ic_send else R.drawable.ic_sms)
            row.findViewById<TextView>(R.id.contactName).text = c.name.ifBlank { c.value }
            row.findViewById<TextView>(R.id.contactDetail).text = when (c.channel) {
                Channel.TELEGRAM -> "Telegram"
                Channel.SMS -> if (c.name.isBlank()) "Text message" else "Text message to ${c.value}"
            }
            row.findViewById<MaterialButton>(R.id.contactRemove).apply {
                isVisible = !isLocked()
                contentDescription = "Remove ${c.name.ifBlank { c.value }}"
                setOnClickListener { removeContact(c) }
            }
            contactList.addView(row)
        }
    }

    private fun removeContact(c: Contact) {
        if (isLocked()) { askToUnlock(); return }
        // The person being removed hears about it too.
        notifyChange(
            "removed ${c.name.ifBlank { c.value }} from their Keyword Guard contacts",
            alsoTelegram = if (c.channel == Channel.TELEGRAM) listOf(c.value) else emptyList(),
            alsoSms = if (c.channel == Channel.SMS) listOf(c.value) else emptyList(),
        )
        val keep = { text: String -> text.lines().filterNot { it.substringBefore('#').trim() == c.value }.joinToString("\n") }
        when (c.channel) {
            Channel.TELEGRAM -> prefs.telegramChatsText = keep(prefs.telegramChatsText)
            Channel.SMS -> prefs.smsNumbersText = keep(prefs.smsNumbersText)
        }
        renderContacts()
        refreshStatus()
        snack("Removed ${c.name.ifBlank { c.value }}")
    }

    private fun addSmsContact(number: String, name: String) {
        if (number in prefs.smsNumbers()) {
            snack("${name.ifBlank { number }} is already on the list")
            return
        }
        val line = if (name.isBlank()) number else "$number  # $name"
        prefs.smsNumbersText = (prefs.smsNumbersText.trimEnd().lines() + line).filter { it.isNotBlank() }.joinToString("\n")
        renderContacts()
        refreshStatus()
        if (checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            askSmsPermission.launch(Manifest.permission.SEND_SMS)
        }
    }

    private fun addTypedNumber() {
        val number = phoneInput.text?.toString().orEmpty().replace(Regex("[^+0-9]"), "")
        if (number.count { it.isDigit() } < 7) {
            phoneInputLayout.error = "Enter the full number, including the country code."
            return
        }
        phoneInputLayout.error = null
        phoneInput.setText("")
        addSmsContact(number, "")
    }

    private fun addPickedContact(uri: Uri) {
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
        )
        contentResolver.query(uri, projection, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val number = c.getString(0)?.replace(Regex("[^+0-9]"), "").orEmpty()
                if (number.isNotEmpty()) addSmsContact(number, c.getString(1).orEmpty())
            }
        }
    }

    private fun findTelegramChats() {
        val token = prefs.telegramToken
        if (token.isBlank()) {
            snack("Paste your Telegram bot token first.")
            return
        }
        snack("Looking for people who messaged your bot…")
        Thread {
            val result = runCatching { AlertSender.fetchTelegramChats(token) }
            runOnUiThread {
                result.onFailure { showMessage("Couldn’t reach Telegram", it.message ?: it.toString()) }
                result.onSuccess { chooseChats(it) }
            }
        }.start()
    }

    private fun chooseChats(chats: List<Pair<String, String>>) {
        if (chats.isEmpty()) {
            showMessage(
                "No one has messaged your bot yet",
                "Ask each person to open your bot in Telegram and press Start, then tap Find on Telegram again. " +
                    "Telegram only shows messages from the last 24 hours."
            )
            return
        }
        val already = prefs.telegramChatIds().toSet()
        val labels = chats.map { it.second }.toTypedArray()
        val checked = chats.map { it.first in already }.toBooleanArray()
        MaterialAlertDialogBuilder(this)
            .setTitle("Who should get alerts?")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
            .setPositiveButton("Save") { _, _ ->
                val found = chats.map { it.first }.toSet()
                val keptOthers = prefs.telegramChatsText.lines()
                    .filter { it.isNotBlank() && it.substringBefore('#').trim() !in found }
                val removed = chats.filterIndexed { i, c -> !checked[i] && c.first in already }
                if (removed.isNotEmpty() && isLocked()) {
                    // Removing people needs the PIN: keep them, and add only the new ones.
                    removed.forEach { r -> checked[chats.indexOf(r)] = true }
                    snack("Unlock settings to remove people.")
                } else {
                    removed.forEach { r ->
                        notifyChange("removed ${r.second} from their Keyword Guard contacts", alsoTelegram = listOf(r.first))
                    }
                }
                val approved = chats.filterIndexed { i, _ -> checked[i] }.map { "${it.first}  # ${it.second}" }
                prefs.telegramChatsText = (keptOthers + approved).joinToString("\n")
                renderContacts()
                refreshStatus()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---- places ---------------------------------------------------------------------------------

    private fun bindPlaces() {
        val only = findViewById<MaterialSwitch>(R.id.placesOnly)
        only.isChecked = prefs.placesOnly
        only.setOnCheckedChangeListener { _, v ->
            prefs.placesOnly = v
            if (v) {
                val names = prefs.places().joinToString(", ") { it.name }.ifBlank { "none added yet" }
                notifyChange("set Keyword Guard to watch only at their places ($names) and pause everywhere else")
                withLocation(background = true) { Places.register(this) }
            }
            Places.register(this)
            Places.sync(this)
            refreshStatus()
        }
        lockedViews += only
        findViewById<TextView>(R.id.placesAutoCommand).text = Places.GRANT_COMMAND
        findViewById<MaterialButton>(R.id.btnCopyGrant).setOnClickListener {
            val cm = getSystemService(android.content.ClipboardManager::class.java)
            cm.setPrimaryClip(android.content.ClipData.newPlainText("Command", Places.GRANT_COMMAND))
            snack("Copied. Run it on your computer with the phone connected.")
        }
        findViewById<MaterialButton>(R.id.btnAddPlace).setOnClickListener { withLocation(background = false) { showAddPlace() } }
        renderPlaces()
    }

    /**
     * Runs [then] once location is allowed. Geofences also need "Allow all the time" ([background]),
     * which Android asks for on a page of its own after the first prompt.
     */
    private fun withLocation(background: Boolean, then: () -> Unit) {
        if (!Places.hasForegroundPermission(this)) {
            afterLocation = { withLocation(background, then) }
            askLocationPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            return
        }
        if (background && !Places.hasPermission(this) && android.os.Build.VERSION.SDK_INT >= 29) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Allow location all the time")
                .setMessage("To notice when you arrive or leave while the app is closed, choose “Allow all the time” on the next screen. Until then, Keyword Guard keeps watching everywhere.")
                .setPositiveButton("Continue") { _, _ -> askBackgroundLocation.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION) }
                .setNegativeButton("Not now", null)
                .show()
            return
        }
        then()
    }

    private fun renderPlaces() {
        placeList.removeAllViews()
        val places = prefs.places()
        if (places.isEmpty()) {
            placeList.addView(TextView(this).apply {
                setTextAppearance(R.style.KG_Text_Help)
                text = "No places yet."
                updatePadding(top = dp(14), bottom = dp(10))
            })
            return
        }
        for (place in places) {
            val row = layoutInflater.inflate(R.layout.item_app, placeList, false)
            row.findViewById<ImageView>(R.id.appIcon).apply {
                setImageResource(R.drawable.ic_place)
                imageTintList = ContextCompat.getColorStateList(this@MainActivity, R.color.lamp)
                updatePadding(left = dp(6), top = dp(6), right = dp(6), bottom = dp(6))
            }
            row.findViewById<TextView>(R.id.appName).text = place.name
            row.findViewById<TextView>(R.id.appDetail).apply {
                text = "Within ${place.radius} m"
                isVisible = true
            }
            row.findViewById<MaterialButton>(R.id.appRemove).apply {
                isVisible = true
                contentDescription = "Remove ${place.name}"
                setOnClickListener { removePlace(place) }
            }
            placeList.addView(row)
        }
    }

    private fun removePlace(place: Place) {
        if (isLocked()) { askToUnlock(); return }
        MaterialAlertDialogBuilder(this)
            .setTitle("Remove ${place.name}?")
            .setMessage(if (prefs.placesOnly) "Keyword Guard will stop watching there." else null)
            .setPositiveButton("Remove") { _, _ ->
                if (prefs.placesOnly) notifyChange("removed the place “${place.name}” where Keyword Guard watches")
                prefs.savePlaces(prefs.places().filterNot { it.id == place.id })
                renderPlaces()
                Places.register(this)
                refreshStatus()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    @SuppressLint("MissingPermission")
    private fun showAddPlace() {
        val view = layoutInflater.inflate(R.layout.dialog_place, null)
        val name = view.findViewById<TextInputEditText>(R.id.placeName)
        val whereLayout = view.findViewById<TextInputLayout>(R.id.placeWhereLayout)
        val where = view.findViewById<TextInputEditText>(R.id.placeWhere)
        val radius = view.findViewById<Slider>(R.id.placeRadius)
        val radiusLabel = view.findViewById<TextView>(R.id.placeRadiusLabel)
        val pasteHelp = "Or paste a spot from Google Maps: long-press it and copy the numbers."
        if (prefs.places().isEmpty()) name.setText("Home")

        radius.value = Places.DEFAULT_RADIUS.toFloat()
        radius.setLabelFormatter { "${it.toInt()} m" }
        val showRadius = { m: Int -> radiusLabel.text = "Counts as there within $m m" }
        showRadius(Places.DEFAULT_RADIUS)
        radius.addOnChangeListener { _, v, _ -> showRadius(v.toInt()) }

        // Fill in where the phone is right now.
        val token = com.google.android.gms.tasks.CancellationTokenSource()
        com.google.android.gms.location.LocationServices.getFusedLocationProviderClient(this)
            .getCurrentLocation(com.google.android.gms.location.Priority.PRIORITY_HIGH_ACCURACY, token.token)
            .addOnSuccessListener { loc ->
                if (loc == null) {
                    whereLayout.helperText = "Couldn’t find where you are. Is location on? $pasteHelp"
                } else if (where.text.isNullOrBlank()) {
                    where.setText(String.format(java.util.Locale.US, "%.5f, %.5f", loc.latitude, loc.longitude))
                    whereLayout.helperText = "Where you are now (accurate to about ${loc.accuracy.roundToInt()} m). $pasteHelp"
                }
            }
            .addOnFailureListener { whereLayout.helperText = "Couldn’t find where you are. $pasteHelp" }

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Add a place")
            .setView(view)
            .setPositiveButton("Save", null)
            .setNegativeButton("Cancel", null)
            .setOnDismissListener { token.cancel() }
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val spot = Place.parseCoordinates(where.text.toString())
            if (spot == null) {
                whereLayout.error = "Use two numbers, like 12.9716, 77.5946"
                return@setOnClickListener
            }
            val place = Place.new(name.text.toString(), spot.first, spot.second, radius.value.toInt())
            prefs.savePlaces(prefs.places() + place)
            dialog.dismiss()
            renderPlaces()
            if (prefs.placesOnly) {
                Places.register(this)
                snack("Added ${place.name}.")
            } else {
                snack("Added ${place.name}. Turn on Only watch at my places to use it.")
            }
            refreshStatus()
        }
    }

    // ---- payment apps and pause for payment ---------------------------------------------------

    private data class AppEntry(val pkg: String, val label: String, val suggested: Boolean)

    private val iconCache = HashMap<String, android.graphics.drawable.Drawable?>()
    private lateinit var paymentList: LinearLayout

    private fun appIcon(pkg: String) = iconCache.getOrPut(pkg) {
        runCatching { packageManager.getApplicationIcon(pkg) }.getOrNull()
    }

    private fun bindPayments() {
        paymentList = findViewById(R.id.paymentList)
        renderPaymentApps()
        val add = findViewById<MaterialButton>(R.id.btnAddPaymentApp)
        add.setOnClickListener { showAppPicker() }
        findViewById<MaterialButton>(R.id.btnUsageAccess).setOnClickListener {
            startActivity(PauseWatchService.usageAccessIntent())
        }
        val each = findViewById<MaterialSwitch>(R.id.pauseAlertEach)
        each.isChecked = prefs.pauseAlertEach
        each.setOnCheckedChangeListener { _, v ->
            if (!v) notifyChange("turned off texts about pausing Keyword Guard for payments", always = true)
            prefs.pauseAlertEach = v
        }
        // Only saves taps, never more unwatched time, so it isn't locked.
        val ask = findViewById<MaterialSwitch>(R.id.askToPause)
        ask.isChecked = prefs.askToPause
        ask.setOnCheckedChangeListener { _, v -> prefs.askToPause = v }
        val long = findViewById<MaterialSwitch>(R.id.longPauseAlert)
        long.isChecked = prefs.longPauseAlert
        long.setOnCheckedChangeListener { _, v ->
            if (!v) notifyChange("turned off texts about pauses longer than 30 minutes", always = true)
            prefs.longPauseAlert = v
        }
        // Adding payment apps is free; removing one needs the PIN and tells your contacts.
        lockedViews += listOf<View>(each, long)
    }

    /** The line under the payment apps: what a pause will do with the permissions the phone has. */
    private fun refreshPaymentHelp() {
        val help = findViewById<TextView>(R.id.usageAccessHelp)
        val button = findViewById<View>(R.id.btnUsageAccess)
        val usage = PauseWatchService.hasUsageAccess(this)
        help.text = when {
            prefs.paymentApps().isEmpty() -> "Add the apps you pay or book tickets with."
            !usage -> "To keep monitoring off for as long as you’re in a payment app, Keyword Guard needs Usage access " +
                "to see which app is open. Until then, pauses last ${Pause.JUST_PAUSE_MINUTES} minutes."
            !MonitorSwitch.canTurnOn(this) -> "Monitoring stays off while you’re in your payment apps. When you leave, " +
                "you’re asked to turn it back on (or set up the one-time USB permission under Places to make it automatic)."
            else -> "Monitoring stays off while you’re in your payment apps and comes back on by itself when you leave."
        }
        button.isVisible = prefs.paymentApps().isNotEmpty() && !usage
    }

    private fun bindAppRow(row: View, pkg: String, label: String, detail: String? = null) {
        row.findViewById<ImageView>(R.id.appIcon).setImageDrawable(appIcon(pkg))
        row.findViewById<TextView>(R.id.appName).text = label
        row.findViewById<TextView>(R.id.appDetail).apply {
            text = detail
            isVisible = detail != null
        }
    }

    private fun renderPaymentApps() {
        paymentList.removeAllViews()
        val apps = prefs.paymentApps()
        if (apps.isEmpty()) {
            paymentList.addView(TextView(this).apply {
                setTextAppearance(R.style.KG_Text_Help)
                text = "No payment apps yet."
                updatePadding(top = dp(14), bottom = dp(10))
            })
        }
        for (pkg in apps) {
            val row = layoutInflater.inflate(R.layout.item_app, paymentList, false)
            val installed = appIcon(pkg) != null
            bindAppRow(row, pkg, Pause.appLabel(this, pkg), if (installed) null else "Not installed")
            row.findViewById<MaterialButton>(R.id.appHome).apply {
                isVisible = installed && PauseShortcuts.canPin(this@MainActivity)
                contentDescription = "Add a pause shortcut for ${Pause.appLabel(this@MainActivity, pkg)} to the home screen"
                setOnClickListener { addHomeShortcut(pkg) }
            }
            row.findViewById<MaterialButton>(R.id.appRemove).apply {
                isVisible = true
                contentDescription = "Remove ${Pause.appLabel(this@MainActivity, pkg)}"
                setOnClickListener { removePaymentApps(listOf(pkg)) }
            }
            paymentList.addView(row)
        }
        refreshPaymentHelp()
    }

    private fun removePaymentApps(pkgs: List<String>) {
        if (pkgs.isEmpty()) return
        if (isLocked()) { askToUnlock(fromTap = true); return }
        val names = pkgs.joinToString(", ") { Pause.appLabel(this, it) }
        notifyChange("removed $names from the apps Keyword Guard pauses for")
        prefs.paymentAppsText = prefs.paymentApps().filterNot { it in pkgs }.joinToString("\n")
        PauseShortcuts.disable(this, pkgs)
        renderPaymentApps()
    }

    /** "⏸ IRCTC" on the home screen: one tap pauses monitoring, then opens IRCTC. */
    private fun addHomeShortcut(pkg: String) {
        val label = Pause.appLabel(this, pkg)
        if (!PauseShortcuts.pin(this, pkg)) {
            snack("Your home screen app doesn’t accept shortcuts.")
            return
        }
        snack("Confirm to add ⏸ $label. Tapping it pauses monitoring, then opens $label.")
    }

    /** Apps with a launcher icon, payment-looking ones first. */
    private fun launchableApps(): List<AppEntry> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        return packageManager.queryIntentActivities(intent, 0)
            .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
            .filter { it.first != packageName }
            .distinctBy { it.first }
            .map { (pkg, label) -> AppEntry(pkg, label, Pause.looksLikePayment(pkg, label)) }
            .sortedWith(compareBy<AppEntry>({ !it.suggested }, { it.label.lowercase() }))
    }

    private fun showAppPicker() {
        val all = launchableApps()
        val saved = prefs.paymentApps()
        val chosen = saved.toMutableSet()
        val view = layoutInflater.inflate(R.layout.dialog_apps, null)
        val list = view.findViewById<android.widget.ListView>(R.id.appList)
        var shown = all

        val adapter = object : android.widget.BaseAdapter() {
            override fun getCount() = shown.size
            override fun getItem(i: Int) = shown[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, convert: View?, parent: android.view.ViewGroup): View {
                val row = convert ?: layoutInflater.inflate(R.layout.item_app, parent, false)
                val app = shown[i]
                bindAppRow(row, app.pkg, app.label, if (app.suggested) "Payment, bank or ticket app" else null)
                row.findViewById<com.google.android.material.checkbox.MaterialCheckBox>(R.id.appCheck).apply {
                    isVisible = true
                    isChecked = app.pkg in chosen
                }
                return row
            }
        }
        list.adapter = adapter
        list.setOnItemClickListener { _, _, i, _ ->
            val pkg = shown[i].pkg
            when {
                pkg !in chosen -> chosen += pkg
                // Unticking an app that's already on the list removes it, which needs the PIN.
                pkg in saved && isLocked() -> askToUnlock(fromTap = true)
                else -> chosen -= pkg
            }
            adapter.notifyDataSetChanged()
        }
        view.findViewById<TextInputEditText>(R.id.appSearch).doAfterTextChanged { q ->
            val query = q.toString().trim()
            shown = if (query.isEmpty()) all else all.filter { it.label.contains(query, ignoreCase = true) }
            adapter.notifyDataSetChanged()
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("Which apps do you pay with?")
            .setView(view)
            .setPositiveButton("Save") { _, _ ->
                // Keep the order: apps already on the list first, then new ones as they appear in the picker.
                val removed = saved.filter { it !in chosen }
                val kept = saved.filter { it in chosen }
                val added = all.map { it.pkg }.filter { it in chosen && it !in saved }
                prefs.paymentAppsText = (kept + added + removed).joinToString("\n")
                if (added.isNotEmpty()) {
                    PauseShortcuts.enable(this, added)
                    askForNotifications()
                }
                // Removing still goes through the PIN check and tells contacts.
                if (removed.isNotEmpty()) removePaymentApps(removed) else renderPaymentApps()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun askForNotifications() {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    /** Pause for payment: pick one of your payment apps, or just pause for 5 minutes. */
    private fun pauseForPayment() {
        if (KeywordMonitorService.instance == null) {
            snack("Monitoring is already off.")
            refreshStatus()
            return
        }
        val apps = prefs.paymentApps().filter { packageManager.getLaunchIntentForPackage(it) != null }
        if (apps.isEmpty()) {
            timedPause(null)
            snack("Tip: add your payment apps under Pause for payment to pause until you leave them.")
            return
        }
        val rows = apps + ""          // "" = just pause, no app
        val adapter = object : android.widget.ArrayAdapter<String>(this, 0, rows) {
            override fun getView(i: Int, convert: View?, parent: android.view.ViewGroup): View {
                val row = convert ?: layoutInflater.inflate(R.layout.item_app, parent, false)
                val pkg = rows[i]
                if (pkg.isEmpty()) {
                    row.findViewById<ImageView>(R.id.appIcon).setImageResource(R.drawable.ic_pause)
                    row.findViewById<ImageView>(R.id.appIcon).imageTintList =
                        ContextCompat.getColorStateList(this@MainActivity, R.color.lamp)
                    row.findViewById<TextView>(R.id.appName).text = "Just pause for ${Pause.JUST_PAUSE_MINUTES} minutes"
                    row.findViewById<TextView>(R.id.appDetail).isVisible = false
                } else {
                    row.findViewById<ImageView>(R.id.appIcon).imageTintList = null
                    bindAppRow(row, pkg, Pause.appLabel(context, pkg))
                }
                row.updatePadding(left = dp(24), right = dp(24))
                return row
            }
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Open which app?")
            .setAdapter(adapter) { _, i -> if (rows[i].isEmpty()) timedPause(null) else pauseFor(rows[i]) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Pause for [pkg] with no time limit, then open it. Needs Usage access to know when you leave. */
    private fun pauseFor(pkg: String) {
        val label = Pause.appLabel(this, pkg)
        if (!PauseWatchService.hasUsageAccess(this)) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Allow usage access")
                .setMessage("To keep monitoring off for as long as you’re in $label, Keyword Guard needs to see which app is open. " +
                    "Turn on Usage access for Keyword Guard, then tap Pause for payment again.")
                .setPositiveButton("Open settings") { _, _ -> startActivity(PauseWatchService.usageAccessIntent()) }
                .setNeutralButton("Pause ${Pause.JUST_PAUSE_MINUTES} min") { _, _ -> timedPause(pkg) }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        val service = KeywordMonitorService.instance ?: return
        askForNotifications()
        Pause.startWatched(this, prefs, pkg)
        service.disableSelf()
        // Give Android a moment to switch monitoring off, so the payment app starts without seeing it.
        main.postDelayed({ openApp(pkg) }, 800)
        refreshStatus()
    }

    /** "Just pause": monitoring off for up to 5 minutes. Opens [pkg] if one was picked. */
    private fun timedPause(pkg: String?) {
        val service = KeywordMonitorService.instance
        if (service == null) {
            snack("Monitoring is already off.")
            refreshStatus()
            return
        }
        askForNotifications()
        val deadline = Pause.start(this, prefs, durationMs = Pause.JUST_PAUSE_MS)
        if (pkg != null) prefs.pauseApp = pkg
        service.disableSelf()
        Toast.makeText(this, "Paused. Turn monitoring back on by ${Pause.time(deadline)}.", Toast.LENGTH_LONG).show()
        if (pkg != null) main.postDelayed({ openApp(pkg) }, 800)
        refreshStatus()
    }

    private fun openApp(pkg: String) {
        val launch = packageManager.getLaunchIntentForPackage(pkg)
        if (launch == null) snack("Couldn’t open ${Pause.appLabel(this, pkg)}.")
        else startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    // ---- AI check and alert settings ------------------------------------------------------------

    private fun bindAiAndSettings() {
        val aiEnabled = findViewById<MaterialSwitch>(R.id.aiEnabled)
        val concern = findViewById<TextInputEditText>(R.id.concern)
        val apiKey = findViewById<TextInputEditText>(R.id.apiKey)
        val model = findViewById<MaterialAutoCompleteTextView>(R.id.model)
        val alertWhenAiFails = findViewById<MaterialSwitch>(R.id.alertWhenAiFails)
        val ownerName = findViewById<TextInputEditText>(R.id.ownerName)
        val includeText = findViewById<MaterialSwitch>(R.id.includeText)
        val tamperAlert = findViewById<MaterialSwitch>(R.id.tamperAlert)
        val cooldown = findViewById<Slider>(R.id.cooldownSlider)
        val typingPause = findViewById<Slider>(R.id.typingPauseSlider)
        val typingPauseLabel = findViewById<TextView>(R.id.typingPauseLabel)
        lockedViews += listOf<View>(
            aiEnabled, findViewById(R.id.concernLayout), findViewById(R.id.apiKeyLayout),
            findViewById(R.id.modelLayout), alertWhenAiFails, findViewById(R.id.ownerNameLayout),
            includeText, tamperAlert, cooldown, typingPause, findViewById(R.id.telegramTokenLayout),
        )

        aiEnabled.isChecked = prefs.aiEnabled
        concern.setText(prefs.concern)
        apiKey.setText(prefs.apiKey)
        model.setText(prefs.model, false)
        alertWhenAiFails.isChecked = prefs.alertWhenAiFails
        ownerName.setText(prefs.ownerName)
        includeText.isChecked = prefs.includeTextInAlert
        tamperAlert.isChecked = prefs.tamperAlert
        // The slider rejects values off its 5-minute steps, so snap the saved value first.
        cooldown.value = ((prefs.cooldownMinutes / 5f).roundToInt() * 5).coerceIn(0, 60).toFloat()
        updateCooldownLabel(cooldown.value.toInt())

        aiEnabled.setOnCheckedChangeListener { _, v -> prefs.aiEnabled = v; refreshStatus(); updatePreview() }
        concern.doAfterTextChanged { prefs.concern = it.toString() }
        apiKey.doAfterTextChanged { prefs.apiKey = it.toString(); refreshStatus() }
        model.doAfterTextChanged { prefs.model = it.toString() }
        alertWhenAiFails.setOnCheckedChangeListener { _, v -> prefs.alertWhenAiFails = v }
        ownerName.doAfterTextChanged { prefs.ownerName = it.toString(); updatePreview() }
        includeText.setOnCheckedChangeListener { _, v -> prefs.includeTextInAlert = v; updatePreview() }
        tamperAlert.setOnCheckedChangeListener { _, v -> prefs.tamperAlert = v }
        val showPause = { s: Int ->
            typingPauseLabel.text = "Check $s seconds after I stop typing, so I can fix typos first"
        }
        typingPause.value = prefs.typingPauseSeconds.toFloat()
        showPause(prefs.typingPauseSeconds)
        typingPause.setLabelFormatter { "${it.toInt()} s" }
        typingPause.addOnChangeListener { _, v, _ ->
            prefs.typingPauseSeconds = v.toInt()
            showPause(v.toInt())
        }
        cooldown.setLabelFormatter { "${it.toInt()} min" }
        cooldown.addOnChangeListener { _, v, _ ->
            prefs.cooldownMinutes = v.toInt()
            updateCooldownLabel(v.toInt())
        }
    }

    private fun updateCooldownLabel(minutes: Int) {
        cooldownLabel.text = if (minutes == 0) {
            "Alert every time a keyword comes up"
        } else {
            "Wait $minutes min before alerting again for the same keyword in the same app"
        }
    }

    // ---- alert message --------------------------------------------------------------------------

    private fun bindTemplate() {
        templateInput = findViewById(R.id.alertTemplate)
        templatePreview = findViewById(R.id.templatePreview)
        placeholderChips = findViewById(R.id.placeholderChips)
        val reset = findViewById<MaterialButton>(R.id.btnResetTemplate)

        templateInput.setText(prefs.alertTemplate)
        templateInput.doAfterTextChanged { prefs.alertTemplate = it.toString(); updatePreview() }

        for ((key, label) in AlertTemplate.PLACEHOLDERS) {
            val chip = Chip(this).apply {
                text = label
                contentDescription = "Insert $label"
                setOnClickListener {
                    val token = "{$key}"
                    val start = templateInput.selectionStart.coerceAtLeast(0)
                    val end = templateInput.selectionEnd.coerceAtLeast(0)
                    templateInput.text?.replace(minOf(start, end), maxOf(start, end), token)
                    templateInput.requestFocus()
                }
            }
            placeholderChips.addView(chip)
        }
        reset.setOnClickListener { templateInput.setText(AlertTemplate.DEFAULT) }
        lockedViews += listOf<View>(findViewById(R.id.templateLayout), reset)
        updatePreview()
    }

    private fun updatePreview() {
        if (!::templatePreview.isInitialized) return
        val aiOn = prefs.aiEnabled && prefs.apiKey.isNotBlank()
        templatePreview.text = AlertTemplate.render(
            prefs.alertTemplate,
            mapOf(
                "name" to prefs.ownerName.ifBlank { "Alex" },
                "keyword" to "casino",
                "app" to "Chrome",
                "how" to "typed or pasted",
                "time" to now(),
                "reason" to if (aiOn) "Searching for casino bonuses fits your goal of stopping gambling." else "",
                "text" to if (prefs.includeTextInAlert) "best online casino bonus" else "",
            ),
        )
    }

    // ---- settings lock ----------------------------------------------------------------------------

    private fun isLocked() = prefs.hasPin && System.currentTimeMillis() >= unlockedUntil

    private fun bindLock() {
        val setPin = findViewById<MaterialButton>(R.id.btnSetPin)
        val removePin = findViewById<MaterialButton>(R.id.btnRemovePin)
        val pinFailAlert = findViewById<MaterialSwitch>(R.id.pinFailAlert)
        val changeAlert = findViewById<MaterialSwitch>(R.id.changeAlert)

        pinFailAlert.isChecked = prefs.pinFailAlert
        changeAlert.isChecked = prefs.changeAlert
        pinFailAlert.setOnCheckedChangeListener { _, v ->
            if (!v) notifyChange("turned off alerts about wrong Keyword Guard PIN tries", always = true)
            prefs.pinFailAlert = v
        }
        changeAlert.setOnCheckedChangeListener { _, v ->
            if (!v) notifyChange("turned off alerts about removed Keyword Guard keywords and contacts", always = true)
            prefs.changeAlert = v
        }
        setPin.setOnClickListener { showSetPinDialog() }
        removePin.setOnClickListener { confirmRemovePin() }
        findViewById<MaterialButton>(R.id.btnLockToggle).setOnClickListener {
            if (isLocked()) askToUnlock() else lockNow()
        }
        lockedViews += listOf<View>(removePin, pinFailAlert, changeAlert)
        findViewById<MaterialButton>(R.id.btnAdmin).setOnClickListener {
            if (isAdminActive()) confirmTurnOffAdmin() else turnOnAdmin()
        }
    }

    // ---- uninstall protection (device admin) -------------------------------------------------------

    private fun isAdminActive() =
        getSystemService(DevicePolicyManager::class.java).isAdminActive(AdminReceiver.component(this))

    private fun turnOnAdmin() {
        addAdmin.launch(Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
            putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, AdminReceiver.component(this@MainActivity))
            putExtra(
                DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                "While this is on, Keyword Guard can’t be uninstalled, force-stopped or have its storage cleared. " +
                    "Switching it off texts your contacts.",
            )
        })
    }

    private fun confirmTurnOffAdmin() {
        if (isLocked()) { askToUnlock(); return }
        MaterialAlertDialogBuilder(this)
            .setTitle("Turn off uninstall protection?")
            .setMessage("Your contacts will get a text saying protection was switched off.")
            .setPositiveButton("Turn off") { _, _ ->
                // AdminReceiver.onDisabled sends the alert.
                getSystemService(DevicePolicyManager::class.java).removeActiveAdmin(AdminReceiver.component(this))
                refreshAfterAdminOff(12)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Android switches the admin off a moment later, and the alert takes a few seconds; keep the screen in step. */
    private fun refreshAfterAdminOff(triesLeft: Int) {
        main.postDelayed({
            refreshAdmin()
            renderLog()
            if (triesLeft > 0) refreshAfterAdminOff(triesLeft - 1)
        }, 500)
    }

    private fun refreshAdmin() {
        val active = isAdminActive()
        findViewById<TextView>(R.id.adminStatus).text = if (active) {
            "On. Keyword Guard can’t be uninstalled, force-stopped or have its storage cleared. Turning this off texts your contacts."
        } else {
            "Off. Anyone holding your phone can uninstall Keyword Guard or clear its storage without your contacts knowing."
        }
        findViewById<MaterialButton>(R.id.btnAdmin).apply {
            text = if (active) "Turn off" else "Turn on"
            // Turning protection on is always allowed; turning it off needs the PIN.
            isEnabled = !(active && isLocked())
        }
    }

    /** Enables or disables everything the PIN protects, and updates the lock banner. */
    private fun applyLock() {
        val locked = isLocked()
        lockedViews.forEach { it.isEnabled = !locked }
        for (i in 0 until placeholderChips.childCount) placeholderChips.getChildAt(i).isEnabled = !locked
        // Setting the first PIN is always allowed; changing it needs the current one.
        findViewById<MaterialButton>(R.id.btnSetPin).apply {
            isEnabled = !locked
            text = if (prefs.hasPin) "Change PIN" else "Set a PIN"
        }
        findViewById<MaterialButton>(R.id.btnRemovePin).isVisible = prefs.hasPin
        findViewById<TextView>(R.id.pinStatus).text = if (prefs.hasPin) {
            "A PIN protects your keywords, contacts and settings."
        } else {
            "No PIN yet. Anyone holding your phone can remove keywords and contacts."
        }

        findViewById<View>(R.id.lockBanner).isVisible = prefs.hasPin
        findViewById<ImageView>(R.id.lockIcon).setImageResource(if (locked) R.drawable.ic_lock else R.drawable.ic_lock_open)
        findViewById<TextView>(R.id.lockTitle).text = if (locked) "Settings are locked" else "Settings unlocked"
        findViewById<TextView>(R.id.lockDetail).text = if (locked) {
            "Keywords are hidden. You can still add keywords and contacts."
        } else {
            "Locks again in 5 minutes, or when you leave the app."
        }
        findViewById<MaterialButton>(R.id.btnLockToggle).text = if (locked) "Unlock" else "Lock now"

        renderKeywords()
        renderContacts()
        refreshAdmin()
        renderLog()
    }

    private fun unlockFor(ms: Long) {
        unlockedUntil = System.currentTimeMillis() + ms
        main.removeCallbacks(relock)
        main.postDelayed(relock, ms)
        applyLock()
    }

    private fun lockNow() {
        unlockedUntil = 0L
        main.removeCallbacks(relock)
        applyLock()
    }

    // ---- tapping a locked setting asks for the PIN ----
    // Greyed-out (disabled) views ignore taps, so the activity spots them on the way in.

    private var lockedTap: View? = null
    private var lockedTapX = 0f
    private var lockedTapY = 0f

    /** Locked controls currently on screen, including the alert message's placeholder chips. */
    private fun lockedTargets(): List<View> =
        lockedViews + (0 until placeholderChips.childCount).map { placeholderChips.getChildAt(it) } +
            findViewById<View>(R.id.btnSetPin)

    private fun View.contains(x: Float, y: Float): Boolean {
        if (!isShown) return false
        val at = IntArray(2)
        getLocationOnScreen(at)
        return x >= at[0] && x < at[0] + width && y >= at[1] && y < at[1] + height
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lockedTap = if (isLocked()) {
                    lockedTargets().firstOrNull { !it.isEnabled && it.contains(ev.rawX, ev.rawY) }
                } else null
                lockedTapX = ev.rawX
                lockedTapY = ev.rawY
            }
            MotionEvent.ACTION_UP -> {
                val target = lockedTap
                lockedTap = null
                val slop = ViewConfiguration.get(this).scaledTouchSlop
                // A tap, not the start of a scroll.
                if (target != null && isLocked() && Math.abs(ev.rawX - lockedTapX) < slop &&
                    Math.abs(ev.rawY - lockedTapY) < slop
                ) {
                    askToUnlock(fromTap = true)
                }
            }
            MotionEvent.ACTION_CANCEL -> lockedTap = null
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun askToUnlock(fromTap: Boolean = false) {
        val waitMs = prefs.pinLockoutUntil - System.currentTimeMillis()
        if (waitMs > 0) {
            snack("Too many wrong tries. Try again in ${(waitMs / 1000) + 1} seconds.")
            return
        }
        showPinDialog(
            title = "Enter your PIN",
            message = "Unlock to see or remove keywords, remove contacts, or change settings.",
            confirm = false,
            action = "Unlock",
        ) { pin, dialog, field ->
            if (prefs.checkPin(pin)) {
                prefs.pinFailures = 0
                dialog.dismiss()
                unlockFor(UNLOCK_MS)
                if (fromTap) snack("Unlocked. Tap the setting again to change it.")
            } else {
                val failures = prefs.pinFailures + 1
                prefs.pinFailures = failures
                val lockout = PinHasher.lockoutMillis(failures)
                prefs.pinLockoutUntil = System.currentTimeMillis() + lockout
                if (failures % 3 == 0 && prefs.pinFailAlert) {
                    val name = prefs.ownerName.ifBlank { "the owner" }
                    sendNotice(
                        "🔒 Keyword Guard: someone entered the wrong settings PIN $failures times on $name’s phone (${now()}).",
                        log = "Wrong PIN entered $failures times. Alerting your contacts.",
                    )
                }
                if (lockout > 0) {
                    dialog.dismiss()
                    snack("Wrong PIN. Try again in ${lockout / 1000} seconds.")
                } else {
                    field.error = "Wrong PIN"
                }
            }
        }
    }

    private fun showSetPinDialog() {
        if (prefs.hasPin && isLocked()) { askToUnlock(); return }
        showPinDialog(
            title = if (prefs.hasPin) "Change PIN" else "Set a PIN",
            message = "Use 4 to 8 digits. For real accountability, let someone you trust choose it.",
            confirm = true,
            action = "Save PIN",
        ) { pin, dialog, field ->
            if (!PinHasher.isValidPin(pin)) {
                field.error = "Use 4 to 8 digits"
                return@showPinDialog
            }
            val hadPin = prefs.hasPin
            prefs.setPin(pin)
            prefs.addLog(if (hadPin) "PIN changed" else "PIN set")
            dialog.dismiss()
            unlockFor(UNLOCK_MS)
            snack("PIN saved. Settings lock when you leave the app.")
        }
    }

    private fun confirmRemovePin() {
        if (isLocked()) { askToUnlock(); return }
        MaterialAlertDialogBuilder(this)
            .setTitle("Remove the PIN?")
            .setMessage("Anyone holding your phone could then remove keywords and contacts.")
            .setPositiveButton("Remove PIN") { _, _ ->
                notifyChange("removed the Keyword Guard settings PIN")
                prefs.clearPin()
                prefs.addLog("PIN removed")
                lockNow()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /**
     * PIN dialog. With [confirm], asks twice and only calls [onSubmit] when both match.
     * The dialog stays open until [onSubmit] dismisses it, so errors can be shown in place.
     */
    private fun showPinDialog(
        title: String,
        message: String,
        confirm: Boolean,
        action: String,
        onSubmit: (pin: String, dialog: AlertDialog, field: TextInputLayout) -> Unit,
    ) {
        val view = layoutInflater.inflate(R.layout.dialog_pin, null)
        view.findViewById<TextView>(R.id.pinMessage).text = message
        val pin1Layout = view.findViewById<TextInputLayout>(R.id.pin1Layout)
        val pin2Layout = view.findViewById<TextInputLayout>(R.id.pin2Layout)
        val pin1 = view.findViewById<TextInputEditText>(R.id.pin1)
        val pin2 = view.findViewById<TextInputEditText>(R.id.pin2)
        pin1Layout.hint = if (confirm) "New PIN" else "PIN"
        pin2Layout.isVisible = confirm
        pin1.doAfterTextChanged { pin1Layout.error = null }
        pin2.doAfterTextChanged { pin2Layout.error = null }

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(view)
            .setPositiveButton(action, null)
            .setNegativeButton("Cancel", null)
            .create()
        val submit = {
            val a = pin1.text?.toString().orEmpty()
            val b = pin2.text?.toString().orEmpty()
            if (confirm && a != b) pin2Layout.error = "The PINs don’t match" else onSubmit(a, dialog, pin1Layout)
        }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { submit() }
            pin1.requestFocus()
        }
        (if (confirm) pin2 else pin1).setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_DONE) { submit(); true } else false
        }
        dialog.show()
    }

    /**
     * Tells contacts about a change that weakens monitoring, e.g. "Alex removed the keyword “casino”".
     * Sent only when change alerts are on, unless [always].
     */
    private fun notifyChange(
        what: String,
        always: Boolean = false,
        alsoTelegram: List<String> = emptyList(),
        alsoSms: List<String> = emptyList(),
    ) {
        if (!always && !prefs.changeAlert) return
        val name = prefs.ownerName.ifBlank { "The phone’s owner" }
        sendNotice("🔔 Keyword Guard: $name $what (${now()}).", "${name.replaceFirstChar { it.uppercase() }} $what.", alsoTelegram, alsoSms)
    }

    private fun sendNotice(
        msg: String,
        log: String,
        alsoTelegram: List<String> = emptyList(),
        alsoSms: List<String> = emptyList(),
    ) {
        prefs.addLog(log)
        val ctx = applicationContext
        Thread {
            val result = AlertSender.sendAll(ctx, prefs, msg, alsoTelegram, alsoSms)
            if (result.failed.isNotEmpty()) prefs.addLog("Change alert: ${result.summary()}")
        }.start()
    }

    private fun now(): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date())

    // ---- tests and log --------------------------------------------------------------------------

    private fun bindTests() {
        findViewById<MaterialButton>(R.id.btnTestAlert).setOnClickListener { sendTestAlert() }
        findViewById<MaterialButton>(R.id.btnTestText).setOnClickListener { testSampleText() }
    }

    private fun sendTestAlert() {
        val name = prefs.ownerName.ifBlank { "Your contact" }
        val msg = "✅ Test from Keyword Guard: $name added you as a trusted contact for keyword alerts."
        snack("Sending test alert…")
        Thread {
            val result = AlertSender.sendAll(this, prefs, msg)
            runOnUiThread { showMessage("Test alert", result.summary().replaceFirstChar { it.uppercase() } + ".") }
        }.start()
    }

    private fun testSampleText() {
        val text = findViewById<TextInputEditText>(R.id.testText).text?.toString().orEmpty()
        if (text.isBlank()) {
            snack("Type a sample sentence first.")
            return
        }
        val matcher = KeywordMatcher(prefs.keywordList())
        val hits = matcher.find(text)
        if (hits.isEmpty()) {
            showMessage("No alert", "None of your keywords are in this text.")
            return
        }
        val kws = hits.map { it.keyword }
        val found = "Found: ${kws.joinToString(", ")}"
        if (!prefs.aiEnabled || prefs.apiKey.isBlank()) {
            showMessage("This would send an alert", "$found\n\nThe AI check is off, so every keyword match is sent.")
            return
        }
        snack("Asking the AI…")
        val snippet = matcher.snippet(text, hits.first())
        Thread {
            val v = AiChecker.check(prefs.apiKey, prefs.model, prefs.concern, "Keyword Guard test", "typed", kws, snippet)
            val (title, body) = when {
                v.ok && v.alert -> "This would send an alert" to "$found\n\nAI: ${v.reason}"
                v.ok -> "No alert: false alarm" to "$found\n\nAI: ${v.reason}"
                prefs.alertWhenAiFails -> "This would send an alert" to "$found\n\nThe AI check failed (${v.reason}), so the alert goes out anyway."
                else -> "No alert" to "$found\n\nThe AI check failed (${v.reason}), and you chose not to alert in that case."
            }
            runOnUiThread { showMessage(title, body) }
        }.start()
    }

    private fun renderLog() {
        logList.removeAllViews()
        val locked = isLocked()
        val entries = prefs.logText().lines().filter { it.isNotBlank() }.take(LOG_SHOWN)
        if (entries.isEmpty()) {
            logList.addView(logText("Nothing yet. Alerts and skipped false alarms show up here.", R.style.KG_Text_Help, 10))
            return
        }
        entries.forEachIndexed { i, entry ->
            if (i > 0) logList.addView(View(this).apply {
                setBackgroundColor(ContextCompat.getColor(context, R.color.m_outline_variant))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
            })
            // Entries are stored as "<time>  <what happened>".
            val time = entry.substringBefore("  ", "")
            // Keywords are always quoted in the log, so they can be hidden while the settings are locked.
            val what = entry.substringAfter("  ", entry).let { if (locked) QUOTED.replace(it, "“•••”") else it }
            if (time.isNotEmpty()) {
                logList.addView(logText(time, com.google.android.material.R.style.TextAppearance_Material3_LabelSmall, 10).apply {
                    setTextColor(ContextCompat.getColor(context, R.color.m_on_surface_variant))
                })
            }
            logList.addView(logText(what, com.google.android.material.R.style.TextAppearance_Material3_BodyMedium, if (time.isEmpty()) 10 else 2).apply {
                setTextColor(ContextCompat.getColor(context, R.color.m_on_surface))
                updatePadding(bottom = dp(10))
            })
        }
    }

    private fun logText(text: String, appearance: Int, topDp: Int) = TextView(this).apply {
        setTextAppearance(appearance)
        this.text = text
        setTextIsSelectable(true)
        updatePadding(top = dp(topDp))
    }

    // ---- helpers --------------------------------------------------------------------------------

    private fun snack(msg: String) = Snackbar.make(scroll, msg, Snackbar.LENGTH_SHORT).show()

    private fun showMessage(title: String, message: String) {
        if (isFinishing) return
        MaterialAlertDialogBuilder(this).setTitle(title).setMessage(message).setPositiveButton("OK", null).show()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    companion object {
        private const val UNLOCK_MS = 5 * 60_000L
        private const val LOG_SHOWN = 5
        private val QUOTED = Regex("“[^”]*”")
    }

    private fun plural(n: Int, one: String, many: String = one + "s") = "$n ${if (n == 1) one else many}"
}
