package com.adyapan.leaddialer

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CallPopupActivity : AppCompatActivity() {

    private lateinit var leadViewModel: LeadViewModel
    private lateinit var callViewModel: CallViewModel
    private lateinit var attendanceViewModel: AttendanceViewModel

    // True while the main call-status bottom-sheet is visible.
    // Used to block back-press so employee MUST give an answer.
    private var isSummarizing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        isActivityActive = true
        super.onCreate(savedInstanceState)

        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }

        leadViewModel = ViewModelProvider(this, LeadViewModelFactory(application))[LeadViewModel::class.java]
        callViewModel = ViewModelProvider(this, CallViewModelFactory(application))[CallViewModel::class.java]
        attendanceViewModel = ViewModelProvider(this, AttendanceViewModelFactory(application))[AttendanceViewModel::class.java]

        // ── Load the call record from the queue ───────────────────────────────
        // First try the intent (direct call trigger), then fallback to the queue head.
        // SAFETY: Wrapped in try-catch because on some OEM ROMs (Oppo/Realme ColorOS,
        // Xiaomi MIUI) the parcelable extra can arrive as null or corrupted when the
        // activity is started from a background/lockscreen trigger, causing a
        // NullPointerException inside Class.isInterface() deep in Android's Parcel code.
        var record: CallRecord? = null
        var calledAtStr: String? = null

        try {
            record = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra("call_record", CallRecord::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra("call_record")
            }
            calledAtStr = intent.getStringExtra("called_at_str")
        } catch (e: Exception) {
            // OEM ROM sent corrupted/null parcelable — swallow crash, fallback to queue below
            Log.w("CallPopupActivity", "Intent parcelable read failed (OEM ROM bug), falling back to queue: ${e.message}")
            record = null
            calledAtStr = null
        }

        if (record == null) {
            val queued = CallPopupNotifier.getNextPending(this)
            if (queued != null) {
                record = queued.first
                calledAtStr = queued.second
            }
        }

        if (calledAtStr.isNullOrBlank() && record != null) {
            calledAtStr = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date(record.calledAt))
        }

        getSharedPreferences(CallManager.PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(CallManager.KEY_PENDING, false)
            .putLong(CallManager.KEY_ACTUAL_END, 0L)
            .putLong(CallManager.KEY_OFFHOOK_TIME, 0L)
            .apply()
        CallManager.callActive = false
        // Note: we do NOT cancel the notification here.
        // It stays until the employee actually selects a status (clearPending is called in saveStatus).

        if (record != null) {
            // Ensure calledAtStr is never null — guard against NullPointerException crash
            val safeCalledAtStr = calledAtStr
                ?: SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date(record.calledAt))

            lifecycleScope.launch(Dispatchers.IO) {
                if (CallManager.currentLead == null) {
                    val cleanPhone = record.phone.filter { it.isDigit() }
                    if (cleanPhone.length >= 10) {
                        try {
                            val db = AppDatabase.getInstance(this@CallPopupActivity)
                            val foundLead = db.leadDao().getAllOnce().firstOrNull { l ->
                                val stored = l.phone.filter { it.isDigit() }
                                stored.takeLast(10) == cleanPhone.takeLast(10)
                            }
                            if (foundLead != null) {
                                CallManager.currentLead = foundLead
                                Log.d("CallPopupActivity", "Associated incoming call with saved lead: ${foundLead.name}")
                            }
                        } catch (e: Exception) {
                            Log.e("CallPopupActivity", "Lead lookup error: ${e.message}")
                        }
                    }
                }
                withContext(Dispatchers.Main) {
                    if (!isFinishing && !isDestroyed) {
                        showCallStatusDialog(record, safeCalledAtStr)
                    }
                }
            }
        } else {
            super.finish()
        }

    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // Do NOT call recreate() here — it would destroy any in-progress dialog
        // (e.g. employee typing "Not Interested" reason) and lose their input.
        // New call record will be loaded from queue via CallPopupNotifier once
        // the current dialog is dismissed and finish() is called normally.
        Log.d("CallPopupActivity", "onNewIntent: new call queued, will show after current dialog closes")
    }

    // Block back-press while the call-status summary sheet is open.
    // Employee MUST pick a status or press Skip.
    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (isSummarizing) {
            // Do nothing — force employee to answer
            return
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    private fun showCallStatusDialog(record: CallRecord, calledAtStr: String) {
        val dialog = BottomSheetDialog(this)
        val view = layoutInflater.inflate(R.layout.bottom_sheet_call_status, null)
        dialog.setContentView(view)

        // ── Block dismiss until employee chooses a status ──────────────────
        dialog.setCancelable(false)          // back press won't close sheet
        dialog.behavior.isHideable = false   // swipe-down won't close sheet
        isSummarizing = true
        // ──────────────────────────────────────────────────────────────────

        var isNavigatingToNextDialog = false

        view.findViewById<TextView>(R.id.tvTitle).text = "Call Summary"
        view.findViewById<TextView>(R.id.tvDetails).text =
            "${record.name.ifBlank { record.phone }} • ${CallManager.formatDuration(record.duration)}"
        view.findViewById<TextView>(R.id.tvCallTime).text = "Called at: $calledAtStr"

        val lead = CallManager.currentLead
        val isManual = lead == null || lead.name == "Manual Dial"

        val layoutSave = view.findViewById<android.view.View>(R.id.layoutSaveLead)
        val btnSave    = view.findViewById<Button>(R.id.btnSaveAsLead)
        if (isManual) {
            layoutSave.visibility = android.view.View.VISIBLE
            btnSave.setOnClickListener {
                isNavigatingToNextDialog = true
                dialog.dismiss()
                showSaveLeadDialog(record, calledAtStr)
            }
        }

        view.findViewById<Button>(R.id.btnAiSummary)?.setOnClickListener {
            showAiSummaryDialog(record)
        }


        val brochureStatuses  = setOf("Interested")
        val messageOnlyStatuses = setOf("Busy", "Not Connected")

        fun saveStatus(selected: String) {
            if (lead != null) {
                if (lead.id != 0) {
                    leadViewModel.updateStatus(lead, selected)
                } else {
                    leadViewModel.insert(
                        lead.copy(
                            status   = selected,
                            calledAt = System.currentTimeMillis()
                        )
                    )
                }
            }

            val updatedRecord = record.copy(status = selected)
            callViewModel.saveRecord(updatedRecord)

            // Asynchronously generate AI Call Summary in background
            lifecycleScope.launch(Dispatchers.IO) {
                val audioFile = CallAudioRecorder.getLatestRecording(this@CallPopupActivity, record.phone)
                val aiResult  = GeminiCallSummarizer.generateSummary(updatedRecord, audioFile, context = this@CallPopupActivity)
                val aiRecord  = updatedRecord.copy(
                    aiSummary = aiResult.aiSummary,
                    aiFullDetails = aiResult.aiFullDetails
                )
                callViewModel.saveRecord(aiRecord)
            }

            CalledNumbersCache.clear(this)
            val willShowWa = (selected in brochureStatuses) || (selected in messageOnlyStatuses)
            if (willShowWa) {
                isNavigatingToNextDialog = true
            }
            dialog.dismiss()

            // Clear confirmation toast
            Toast.makeText(this, "✅ Saved: $selected", Toast.LENGTH_SHORT).show()

            if (selected in brochureStatuses) {
                showWhatsAppDialog(record, status = selected, showBrochure = true)
            } else if (selected in messageOnlyStatuses) {
                showWhatsAppDialog(record, status = selected, showBrochure = false)
            } else {
                finish()
            }
        }

        val allButtons = listOf(
            view.findViewById<Button>(R.id.btnConnected),
            view.findViewById<Button>(R.id.btnNotConnected),
            view.findViewById<Button>(R.id.btnBusy),
            view.findViewById<Button>(R.id.btnInterested),
            view.findViewById<Button>(R.id.btnNotInterested),
            view.findViewById<Button>(R.id.btnCustom),
        )

        fun disableAllButtons() {
            allButtons.forEach { it.isEnabled = false; it.alpha = 0.5f }
        }

        view.findViewById<Button>(R.id.btnConnected).setOnClickListener    {
            disableAllButtons()
            saveStatus("Wrong Number")
        }
        view.findViewById<Button>(R.id.btnNotConnected).setOnClickListener {
            disableAllButtons()
            saveStatus("Not Connected")
        }
        view.findViewById<Button>(R.id.btnBusy).setOnClickListener {
            disableAllButtons()
            saveStatus("Busy")
        }
        view.findViewById<Button>(R.id.btnInterested).setOnClickListener   {
            disableAllButtons()
            saveStatus("Interested")
        }
        view.findViewById<Button>(R.id.btnNotInterested).setOnClickListener {
            disableAllButtons()
            isNavigatingToNextDialog = true
            dialog.dismiss()
            showNotInterestedReasonDialog(record)
        }
        view.findViewById<Button>(R.id.btnCustom).setOnClickListener {
            disableAllButtons()
            isNavigatingToNextDialog = true
            dialog.dismiss()
            showCustomStatusDialog(record)
        }
        view.findViewById<Button>(R.id.btnSkip).setOnClickListener {
            // Skip = employee saw the popup but chose not to categorize
            // Mark as "Connected" (call happened, duration > 0) so admin sees it correctly
            disableAllButtons()
            saveStatus("Connected")
        }

        dialog.setOnDismissListener {
            isSummarizing = false
            if (!isNavigatingToNextDialog) {
                // If dismissed without selecting a status, mark as "Connected"
                // so admin doesn't see "Pending" for completed calls
                lifecycleScope.launch(Dispatchers.IO) {
                    try {
                        val dao = AppDatabase.getInstance(this@CallPopupActivity).callRecordDao()
                        val existing = dao.getByPhoneAndTime(record.phone.filter { it.isDigit() }, record.calledAt)
                        if (existing != null && existing.status == "Pending") {
                            dao.updateDurationAndStatus(
                                existing.phone, existing.calledAt,
                                if (existing.duration > 0) existing.duration else record.duration,
                                "Connected"
                            )
                            FirestoreSource.saveCallRecord(existing.copy(status = "Connected"))
                            Log.d("CallPopupActivity", "Popup dismissed — auto-marked as Connected")
                        }
                    } catch (e: Exception) {
                        Log.w("CallPopupActivity", "Auto-Connected update failed: ${e.message}")
                    }
                }
                finish()
            }
        }
        dialog.show()
    }

    // ── Save as Lead dialog ───────────────────────────────────────────────────
    private fun showSaveLeadDialog(record: CallRecord, calledAtStr: String) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_save_lead, null)

        val etName    = dialogView.findViewById<EditText>(R.id.etLeadName)
        val etCollege = dialogView.findViewById<EditText>(R.id.etLeadCollege)
        val etCity    = dialogView.findViewById<EditText>(R.id.etLeadCity)
        val tvPhone   = dialogView.findViewById<TextView>(R.id.tvLeadPhone)

        tvPhone.text = "${record.phone}"

        val saveDialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .setCancelable(false)
            .create()

        saveDialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        dialogView.findViewById<Button>(R.id.btnSaveLeadConfirm).setOnClickListener {
            val name    = etName.text.toString().trim()
            val college = etCollege.text.toString().trim()
            val city    = etCity.text.toString().trim()

            if (name.isBlank()) {
                etName.error = "Name required"
                return@setOnClickListener
            }

            val newLead = Lead(
                name        = name,
                phone       = record.phone,
                status      = "Connected",
                collegeName = college,
                collegeCity = city,
                calledAt    = System.currentTimeMillis()
            )
            leadViewModel.insert(newLead)

            CallManager.currentLead = null
            callViewModel.saveRecord(record.copy(name = name, status = "Connected"))

            saveDialog.dismiss()
            Toast.makeText(this, "Lead saved: $name", Toast.LENGTH_SHORT).show()
            finish()
        }

        dialogView.findViewById<Button>(R.id.btnCancelSaveLead).setOnClickListener {
            saveDialog.dismiss()
            CallManager.currentLead = null
            finish()
        }

        saveDialog.show()
    }



    private fun showWhatsAppDialog(record: CallRecord, status: String, showBrochure: Boolean = true) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_whatsapp_message, null)

        val etName         = dialogView.findViewById<EditText>(R.id.etWaStudentName)
        val etWaPhone      = dialogView.findViewById<EditText>(R.id.etWaPhoneNumber)
        val etCourseSearch = dialogView.findViewById<EditText>(R.id.etCourseSearch)
        val spinnerCourse  = dialogView.findViewById<Spinner>(R.id.spinnerCourse)
        val spinnerLang    = dialogView.findViewById<Spinner>(R.id.spinnerLanguage)
        val btnGenerate    = dialogView.findViewById<Button>(R.id.btnGenerateMsg)
        val tvGenerating   = dialogView.findViewById<TextView>(R.id.tvGenerating)
        val etMessage      = dialogView.findViewById<EditText>(R.id.etMessagePreview)
        val btnSend        = dialogView.findViewById<Button>(R.id.btnSendWa)
        val btnBrochure    = dialogView.findViewById<Button>(R.id.btnSendBrochure)
        val btnSendMsgOnly = dialogView.findViewById<Button>(R.id.btnSendMsgOnly)
        val btnCancel      = dialogView.findViewById<Button>(R.id.btnCancelWa)
        val btnCopy        = dialogView.findViewById<Button>(R.id.btnCopyMsg)

        etName.setText(record.name)
        etWaPhone.setText(record.phone)

        btnCopy.setOnClickListener {
            val msg = etMessage.text.toString()
            if (msg.isBlank()) {
                Toast.makeText(this, "Nothing to copy", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val clipboard = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val clip = android.content.ClipData.newPlainText("WhatsApp Message", msg)
            clipboard.setPrimaryClip(clip)
            Toast.makeText(this, "Copied to clipboard!", Toast.LENGTH_SHORT).show()
        }

        data class Brochure(val title: String, val link: String)
        val allBrochures = mutableListOf<Brochure>()
        try {
            val json = assets.open("brochures.json").bufferedReader().readText()
            val arr  = org.json.JSONArray(json)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                allBrochures.add(Brochure(obj.getString("title"), obj.getString("link")))
            }
        } catch (e: Exception) { android.util.Log.e("WA", "brochures load error: ${e.message}") }

        var filteredBrochures = allBrochures.toMutableList()

        fun updateCourseSpinner(list: List<Brochure>) {
            spinnerCourse.adapter = ArrayAdapter(this,
                android.R.layout.simple_spinner_item, list.map { it.title }
            ).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        }
        updateCourseSpinner(filteredBrochures)

        etCourseSearch.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {
                val q = s.toString().lowercase()
                filteredBrochures = allBrochures.filter { it.title.lowercase().contains(q) }.toMutableList()
                updateCourseSpinner(filteredBrochures)
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })

        spinnerLang.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item,
            WhatsAppMessageGenerator.LANGUAGES.map { "${it.first} — ${it.second}" }
        ).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }

        val waDialog = AlertDialog.Builder(this).setView(dialogView).setCancelable(true).create()
        waDialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        waDialog.setOnDismissListener { finish() }


        if (!showBrochure) {
            dialogView.findViewById<android.view.View>(R.id.etCourseSearch)?.visibility  = android.view.View.GONE
            dialogView.findViewById<android.view.View>(R.id.spinnerCourse)?.visibility   = android.view.View.GONE
            dialogView.findViewById<android.view.View>(R.id.btnSendBrochure)?.visibility = android.view.View.GONE
            dialogView.findViewById<android.view.View>(R.id.btnSendWa)?.visibility       = android.view.View.GONE
            dialogView.findViewById<android.view.View>(R.id.tvDownloadStatus)?.visibility = android.view.View.GONE
        }

        // ── Generate: AI message + brochure link ─────────────────────────────
        btnGenerate.setOnClickListener {
            val course = filteredBrochures.getOrNull(spinnerCourse.selectedItemPosition)
            val lang   = WhatsAppMessageGenerator.LANGUAGES[spinnerLang.selectedItemPosition].first
            btnGenerate.isEnabled = false
            btnGenerate.text      = "Generating..."
            tvGenerating.visibility = android.view.View.VISIBLE
            etMessage.setText("")

            val currentName = etName.text.toString().trim()
            lifecycleScope.launch {
                val aiMsg = WhatsAppMessageGenerator.generateMessage(
                    context = this@CallPopupActivity, studentName = currentName, language = lang, callStatus = status
                )
                etMessage.setText(aiMsg)
                tvGenerating.visibility = android.view.View.GONE
                btnGenerate.isEnabled = true
                btnGenerate.text      = "Regenerate"
            }
        }

        val tvDownloadStatus = dialogView.findViewById<TextView>(R.id.tvDownloadStatus)

        btnSend.setOnClickListener {
            val msg     = etMessage.text.toString().trim()
            val waPhone = etWaPhone.text.toString().trim()
            val course  = filteredBrochures.getOrNull(spinnerCourse.selectedItemPosition)
            
            if (waPhone.isEmpty()) {
                Toast.makeText(this, "Please enter WhatsApp number", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (msg.isEmpty()) {
                Toast.makeText(this, "Please generate the message first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (course == null) {
                Toast.makeText(this, "Please select a course", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            btnSend.isEnabled     = false
            btnBrochure.isEnabled = false
            tvDownloadStatus.visibility = android.view.View.VISIBLE
            tvDownloadStatus.text = "Downloading PDF brochure..."

            lifecycleScope.launch {
                val error = BrochureSharer.downloadAndShare(
                    context     = this@CallPopupActivity,
                    phone       = waPhone,
                    courseTitle = course.title,
                    driveLink   = course.link,
                    message     = msg
                )
                if (error != null) {
                    tvDownloadStatus.text = "$error"
                    btnSend.isEnabled     = true
                    btnBrochure.isEnabled = true
                } else {
                    waDialog.dismiss()
                    finish()
                }
            }
        }


        btnSendMsgOnly.setOnClickListener {
            val msg     = etMessage.text.toString().trim()
            val waPhone = etWaPhone.text.toString().trim()
            if (waPhone.isEmpty()) {
                Toast.makeText(this, "Please enter WhatsApp number", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (msg.isEmpty()) {
                Toast.makeText(this, "Please generate the message first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            sendWhatsApp(waPhone, msg)
            waDialog.dismiss()
            finish()
        }


        btnBrochure.setOnClickListener {
            val waPhone = etWaPhone.text.toString().trim()
            if (waPhone.isEmpty()) {
                Toast.makeText(this, "Please enter WhatsApp number", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val course = filteredBrochures.getOrNull(spinnerCourse.selectedItemPosition)
            if (course == null) {
                Toast.makeText(this, "Please select a course first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val simpleMsg = "Namaste ${record.name} ji! \n\n" +
                "*${course.title}* ka brochure dekhen.\n— Adyapan Team"
            btnSend.isEnabled     = false
            btnBrochure.isEnabled = false
            tvDownloadStatus.visibility = android.view.View.VISIBLE
            tvDownloadStatus.text = "Downloading PDF brochure..."

            lifecycleScope.launch {
                val error = BrochureSharer.downloadAndShare(
                    context     = this@CallPopupActivity,
                    phone       = waPhone,
                    courseTitle = course.title,
                    driveLink   = course.link,
                    message     = simpleMsg
                )
                if (error != null) {
                    tvDownloadStatus.text = "$error"
                    btnSend.isEnabled     = true
                    btnBrochure.isEnabled = true
                } else {
                    waDialog.dismiss()
                    finish()
                }
            }
        }

        btnCancel.setOnClickListener { waDialog.dismiss(); finish() }
        waDialog.show()
    }
    private fun sendWhatsApp(phone: String, message: String) {
        val clean = phone.filter { it.isDigit() }
        // Only add 91 prefix for 10-digit Indian numbers (avoid double-prefix)
        val fullPhone = when {
            clean.length == 10                              -> "91$clean"          // Standard Indian mobile
            clean.length == 12 && clean.startsWith("91")   -> clean               // Already has +91
            clean.length == 11 && clean.startsWith("0")    -> "91${clean.drop(1)}"// Landline-style 0XXXXXXXXXX
            else                                           -> clean               // International / unknown — use as-is
        }
        try {
            val encoded = java.net.URLEncoder.encode(message, "UTF-8")
            val intent = Intent(Intent.ACTION_VIEW).apply {
                data = Uri.parse("whatsapp://send?phone=$fullPhone&text=$encoded")
            }
            val chooser = Intent.createChooser(intent, "Select WhatsApp Application")
            startActivity(chooser)
        } catch (e: Exception) {
            Toast.makeText(this, "WhatsApp is not opening", Toast.LENGTH_SHORT).show()
        }
    }


    private fun showNotInterestedReasonDialog(record: CallRecord) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_not_interested_reason, null)

        val etReason   = dialogView.findViewById<EditText>(R.id.etNotInterestedReason)
        val tvCount    = dialogView.findViewById<android.widget.TextView>(R.id.tvWordCount)
        val btnConfirm = dialogView.findViewById<Button>(R.id.btnConfirmNotInterested)
        val btnCancel  = dialogView.findViewById<Button>(R.id.btnCancelNotInterested)

        val niDialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .setCancelable(false)
            .create()
        niDialog.window?.setBackgroundDrawableResource(android.R.color.transparent)


        etReason.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {
                val words = s.toString().trim().split("\\s+".toRegex()).filter { it.isNotEmpty() }.size
                tvCount.text = "$words / 15 words"
                tvCount.setTextColor(
                    if (words in 10..15) android.graphics.Color.parseColor("#16A34A")
                    else android.graphics.Color.parseColor("#9CA3AF")
                )
            }
        })

        btnConfirm.setOnClickListener {
            val reason = etReason.text.toString().trim()
            val words  = reason.split("\\s+".toRegex()).filter { it.isNotEmpty() }.size
            if (reason.isBlank()) {
                etReason.error = "Please write the reason"
                return@setOnClickListener
            }
            if (words > 15) {
                etReason.error = "Please keep it under 15 words"
                return@setOnClickListener
            }


            val statusClean = "Not Interested"
            val lead = CallManager.currentLead
            if (lead != null) {
                if (lead.id != 0) leadViewModel.updateStatusAndNotes(lead, statusClean, reason)
                else leadViewModel.insert(lead.copy(status = statusClean, notes = reason, calledAt = System.currentTimeMillis()))
            }
            callViewModel.saveRecord(record.copy(status = statusClean))
            CalledNumbersCache.clear(this)

            niDialog.dismiss()
            Toast.makeText(this, "Not Interested saved", Toast.LENGTH_SHORT).show()
            finish()
        }

        btnCancel.setOnClickListener { niDialog.dismiss(); finish() }
        niDialog.show()
    }

    private fun showCustomStatusDialog(record: CallRecord) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_custom_status, null)

        val etCustom   = dialogView.findViewById<EditText>(R.id.etCustomStatus)
        val tvCount    = dialogView.findViewById<android.widget.TextView>(R.id.tvCustomWordCount)
        val btnConfirm = dialogView.findViewById<Button>(R.id.btnConfirmCustom)
        val btnCancel  = dialogView.findViewById<Button>(R.id.btnCancelCustom)

        val customDialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .setCancelable(false)
            .create()
        customDialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        // Live word count
        etCustom.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {
                val words = s.toString().trim().split("\\s+".toRegex()).filter { it.isNotEmpty() }.size
                tvCount.text = "$words / 15 words"
                tvCount.setTextColor(
                    if (words in 10..15) android.graphics.Color.parseColor("#16A34A")
                    else android.graphics.Color.parseColor("#9CA3AF")
                )
            }
        })

        btnConfirm.setOnClickListener {
            val note  = etCustom.text.toString().trim()
            val words = note.split("\\s+".toRegex()).filter { it.isNotEmpty() }.size
            if (note.isBlank()) {
                etCustom.error = "Please write something"
                return@setOnClickListener
            }
            if (words > 15) {
                etCustom.error = "Please keep it under 15 words"
                return@setOnClickListener
            }

            val statusClean = "Custom"
            val lead = CallManager.currentLead
            if (lead != null) {
                if (lead.id != 0) leadViewModel.updateStatusAndNotes(lead, statusClean, note)
                else leadViewModel.insert(lead.copy(status = statusClean, notes = note, calledAt = System.currentTimeMillis()))
            }
            callViewModel.saveRecord(record.copy(status = statusClean, note = note))
            CalledNumbersCache.clear(this)

            customDialog.dismiss()
            Toast.makeText(this, "Status saved", Toast.LENGTH_SHORT).show()

            finish()
        }

        btnCancel.setOnClickListener { customDialog.dismiss(); finish() }
        customDialog.show()
    }

    override fun finish() {
        val lead = CallManager.currentLead
        if (lead != null && lead.name == "Manual Dial" && !isFinishing) {
            // Clear FIRST to prevent recursive finish() → infinite loop
            CallManager.currentLead = null
            showSaveLeadEndDialog(lead)
        } else {
            // Pop the current call (the one that was just completed/marked/skipped)
            CallPopupNotifier.popPending(this)

            if (CallPopupNotifier.hasPending(this)) {
                // There are still more calls in the queue — show next popup
                Log.d("CallPopupActivity", "Remaining calls in queue — reloading popup")
                val intent = Intent(this, CallPopupActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
                startActivity(intent)
                super.finish()
            } else {
                // Queue is empty — bring main app to foreground
                Log.d("CallPopupActivity", "Queue empty — opening app after popup close")
                try {
                    val mainIntent = Intent(this, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                                Intent.FLAG_ACTIVITY_CLEAR_TOP
                    }
                    startActivity(mainIntent)
                } catch (e: Exception) {
                    Log.w("CallPopupActivity", "Could not open MainActivity: ${e.message}")
                }
                super.finish()
            }
        }
    }



    private fun showSaveLeadEndDialog(lead: Lead) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_save_lead, null)

        val etName    = dialogView.findViewById<EditText>(R.id.etLeadName)
        val etCollege = dialogView.findViewById<EditText>(R.id.etLeadCollege)
        val etCity    = dialogView.findViewById<EditText>(R.id.etLeadCity)
        val tvPhone   = dialogView.findViewById<TextView>(R.id.tvLeadPhone)

        etName.setText("")
        tvPhone.text = "${lead.phone}"

        val saveDialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .setCancelable(false)
            .create()

        saveDialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        dialogView.findViewById<Button>(R.id.btnSaveLeadConfirm).setOnClickListener {
            val name    = etName.text.toString().trim()
            val college = etCollege.text.toString().trim()
            val city    = etCity.text.toString().trim()

            if (name.isBlank()) {
                etName.error = "Name required"
                return@setOnClickListener
            }

            lifecycleScope.launch(Dispatchers.IO) {
                val existing = AppDatabase.getInstance(applicationContext).leadDao().getByPhone(lead.phone)
                if (existing != null) {
                    val updated = existing.copy(
                        name        = name,
                        collegeName = college,
                        collegeCity = city
                    )
                    leadViewModel.updateLeadDirectly(updated)
                } else {
                    val newLead = Lead(
                        name        = name,
                        phone       = lead.phone,
                        status      = lead.status,
                        collegeName = college,
                        collegeCity = city,
                        calledAt    = lead.calledAt
                    )
                    leadViewModel.insert(newLead)
                }

                // Also update CallRecord if any
                val records = callViewModel.allRecords.value ?: emptyList()
                val lastRecord = records.find { it.phone == lead.phone }
                if (lastRecord != null) {
                    callViewModel.saveRecord(lastRecord.copy(name = name))
                }

                withContext(Dispatchers.Main) {
                    saveDialog.dismiss()
                    Toast.makeText(this@CallPopupActivity, "Lead saved: $name", Toast.LENGTH_SHORT).show()
                    CallManager.currentLead = null
                    finish()
                }
            }
        }

        dialogView.findViewById<Button>(R.id.btnCancelSaveLead).setOnClickListener {
            saveDialog.dismiss()
            CallManager.currentLead = null
            finish()
        }

        saveDialog.show()
    }

    private fun showAiSummaryDialog(record: CallRecord) {
        val progressDialog = AlertDialog.Builder(this)
            .setTitle("Analyzing Call with AI...")
            .setMessage("Generating full call details & 3 key takeaways...")
            .setCancelable(false)
            .create()
        progressDialog.show()

        lifecycleScope.launch(Dispatchers.IO) {
            val audioFile = CallAudioRecorder.getLatestRecording(this@CallPopupActivity, record.phone)
            val result = GeminiCallSummarizer.generateSummary(record, audioFile, context = this@CallPopupActivity)

            withContext(Dispatchers.Main) {
                // Guard: do NOT show dialog if Activity is already finishing/destroyed
                // Prevents BadTokenException (window already destroyed)
                if (isFinishing || isDestroyed) {
                    progressDialog.dismiss()
                    return@withContext
                }
                progressDialog.dismiss()

                val dialogView = layoutInflater.inflate(R.layout.dialog_ai_summary, null)
                dialogView.findViewById<TextView>(R.id.tvAiFullDetails).text = result.aiFullDetails
                dialogView.findViewById<TextView>(R.id.tvAiTop3).text = result.aiSummary

                AlertDialog.Builder(this@CallPopupActivity)
                    .setTitle("✨ AI Call Summary")
                    .setView(dialogView)
                    .setPositiveButton("Close", null)
                    .show()
            }
        }
    }

    override fun onDestroy() {
        isActivityActive = false
        super.onDestroy()
    }

    companion object {
        @Volatile var isActivityActive = false
    }
}