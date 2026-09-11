package com.adyapan.leaddialer

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.cardview.widget.CardView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.switchmaterial.SwitchMaterial
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.launch

class SettingsFragment : Fragment() {

    private lateinit var viewModel: LeadViewModel

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_settings, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val factory = LeadViewModelFactory(requireActivity().application)
        viewModel = ViewModelProvider(requireActivity(), factory)[LeadViewModel::class.java]

        val btnSync          = view.findViewById<Button>(R.id.btnSyncSheets)
        val btnForceFullSync = view.findViewById<Button>(R.id.btnForceFullSync)
        val btnLogout        = view.findViewById<Button>(R.id.btnLogout)
        val tvTotalLeads     = view.findViewById<TextView>(R.id.tvSettingsTotalLeads)
        val tvSyncStatus     = view.findViewById<TextView>(R.id.tvSyncStatus)

        // ── Language Selector ──────────────────────────────────────────────────
        val cardLang        = view.findViewById<View>(R.id.cardLanguage)
        val tvCurrLang      = view.findViewById<TextView>(R.id.tvCurrentLanguage)

        fun updateLangDisplay(code: String) {
            tvCurrLang?.text = when (code.lowercase()) {
                "hi" -> "🇮🇳 Hindi (हिंदी)"
                "te" -> "🌸 Telugu (తెలుగు)"
                else -> "🇬🇧 English"
            }
        }

        val appPrefs = requireContext().getSharedPreferences("app_lang_prefs", android.content.Context.MODE_PRIVATE)
        val savedLang = appPrefs.getString("preferred_lang", "en") ?: "en"
        updateLangDisplay(savedLang)

        cardLang?.setOnClickListener {
            val languages = arrayOf("🇮🇳 Hindi (हिंदी)", "🌸 Telugu (తెలుగు)", "🇬🇧 English")
            val langCodes = arrayOf("hi", "te", "en")
            val currentCode = appPrefs.getString("preferred_lang", "en") ?: "en"
            val selectedIndex = langCodes.indexOf(currentCode).coerceAtLeast(0)

            AlertDialog.Builder(requireContext())
                .setTitle("Select Notification Language")
                .setSingleChoiceItems(languages, selectedIndex) { dialog, which ->
                    val chosenCode = langCodes[which]
                    appPrefs.edit().putString("preferred_lang", chosenCode).apply()
                    updateLangDisplay(chosenCode)

                    // Update FCM Topics
                    LanguageNotificationManager.updateFcmTopics(chosenCode)

                    // Update Firestore user document
                    val uid = FirebaseAuth.getInstance().currentUser?.uid
                    if (uid != null) {
                        com.google.firebase.firestore.FirebaseFirestore.getInstance()
                            .collection("users")
                            .document(uid)
                            .update("preferredLanguage", chosenCode)
                    }

                    Toast.makeText(requireContext(), "Notification language set to ${languages[which]}", Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        viewModel.totalLeads.observe(viewLifecycleOwner) { count ->
            tvTotalLeads.text = "Total Leads in Database: $count"
        }

        // ── Google Sheets Sync ─────────────────────────────────────────────────
        btnSync.setOnClickListener {
            val leads = viewModel.allLeads.value
            if (leads.isNullOrEmpty()) {
                Toast.makeText(requireContext(), "No leads to sync", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            btnSync.isEnabled = false
            btnSync.text      = "Syncing..."
            tvSyncStatus.text = "Syncing ${leads.size} leads to Google Sheets..."
            tvSyncStatus.visibility = View.VISIBLE

            lifecycleScope.launch {
                val success = SheetsSync.syncAllLeads(requireContext(), leads)
                btnSync.isEnabled = true
                btnSync.text      = "Sync to Google Sheets"
                if (success) {
                    tvSyncStatus.text = "Synced successfully! Check Google Sheets."
                    Toast.makeText(requireContext(), "Synced to Google Sheets!", Toast.LENGTH_SHORT).show()
                } else {
                    tvSyncStatus.text = "Sync failed. Check internet connection."
                    Toast.makeText(requireContext(), "Sync failed. Check internet.", Toast.LENGTH_SHORT).show()
                }
            }
        }

        // ── Force Full Sync — Restore ALL call history to Sheet ───────────────
        btnForceFullSync.setOnClickListener {
            AlertDialog.Builder(requireContext())
                .setTitle("Restore All Calls to Sheet?")
                .setMessage("Yeh saare call records dobara Google Sheet mein bhejega. Agar sheet mein data delete hua ho to wapas aa jaayega. Continue?")
                .setPositiveButton("Yes, Restore") { _, _ ->
                    btnForceFullSync.isEnabled = false
                    btnForceFullSync.text      = "Uploading..."
                    tvSyncStatus.text          = "Fetching all records..."
                    tvSyncStatus.visibility    = View.VISIBLE

                    lifecycleScope.launch {
                        try {
                            val db      = AppDatabase.getInstance(requireContext())
                            val allRecs = db.callRecordDao().getAllOnce()

                            if (allRecs.isEmpty()) {
                                tvSyncStatus.text = "ℹ No call records found in local database."
                                btnForceFullSync.isEnabled = true
                                btnForceFullSync.text      = "Restore All Calls to Sheet"
                                return@launch
                            }

                            tvSyncStatus.text = "Sending ${allRecs.size} records in batches..."

                            // Send in batches of 150 to avoid timeout
                            val batchSize = 150
                            var success   = true
                            var sent      = 0
                            allRecs.chunked(batchSize).forEachIndexed { idx, batch ->
                                tvSyncStatus.text = "Batch ${idx + 1}/${(allRecs.size + batchSize - 1) / batchSize} (${sent}/${allRecs.size} sent)..."
                                val ok = SheetsSync.syncCallRecords(requireContext(), batch)
                                if (!ok) success = false
                                sent += batch.size
                            }

                            btnForceFullSync.isEnabled = true
                            btnForceFullSync.text      = "Restore All Calls to Sheet"

                            if (success) {
                                tvSyncStatus.text = "${allRecs.size} records restored to Google Sheet!"
                                Toast.makeText(requireContext(), "All call records restored!", Toast.LENGTH_LONG).show()
                            } else {
                                tvSyncStatus.text = "Some batches failed. Try again."
                                Toast.makeText(requireContext(), "Partial sync. Check internet.", Toast.LENGTH_LONG).show()
                            }
                        } catch (e: Exception) {
                            btnForceFullSync.isEnabled = true
                            btnForceFullSync.text      = "Restore All Calls to Sheet"
                            tvSyncStatus.text          = "Error: ${e.message}"
                        }
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }



        // ── Logout ─────────────────────────────────────────────────────────────
        btnLogout.setOnClickListener {
            AlertDialog.Builder(requireContext())
                .setTitle("Logout")
                .setMessage("Are you sure you want to logout?")
                .setPositiveButton("Logout") { _, _ ->
                    // Show syncing progress before logout to prevent data loss
                    val progressDialog = AlertDialog.Builder(requireContext())
                        .setTitle("Syncing Data")
                        .setMessage("Uploading pending call records to cloud before logout...")
                        .setCancelable(false)
                        .create()
                    progressDialog.show()

                    LoginPage.logout(requireContext()) {
                        // onSyncDone — called on Main thread after sync completes
                        progressDialog.dismiss()
                        val intent = Intent(requireContext(), LoginPage::class.java)
                        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                        startActivity(intent)
                        requireActivity().finish()
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        // ── Request Account Deletion ───────────────────────────────────────────
        val btnRequestDeletion = view.findViewById<Button>(R.id.btnRequestDeletion)
        btnRequestDeletion.setOnClickListener {
            AlertDialog.Builder(requireContext())
                .setTitle("Request Account Deletion")
                .setMessage("Are you sure you want to submit an account deletion request? This will compose an email to support@adyapan.com requesting the permanent removal of your account and all associated data.")
                .setPositiveButton("Submit Request") { _, _ ->
                    val currentUserEmail = FirebaseAuth.getInstance().currentUser?.email ?: "N/A"
                    val emailSubject = "Adyapan CRM - Account Deletion Request"
                    val emailBody = """
                        Dear Support Team,

                        I am writing to request the permanent deletion of my Adyapan CRM account and all associated personal data from your systems.

                        Account Details:
                        - Registered Email Address: $currentUserEmail

                        Please let me know once the deletion has been successfully processed.

                        Regards,
                        $currentUserEmail
                    """.trimIndent()

                    val intent = Intent(Intent.ACTION_SENDTO).apply {
                        data = android.net.Uri.parse("mailto:")
                        putExtra(Intent.EXTRA_EMAIL, arrayOf("support@adyapan.com"))
                        putExtra(Intent.EXTRA_SUBJECT, emailSubject)
                        putExtra(Intent.EXTRA_TEXT, emailBody)
                    }

                    try {
                        startActivity(Intent.createChooser(intent, "Send email..."))
                    } catch (e: Exception) {
                        Toast.makeText(requireContext(), "No email application found", Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        // ── SIM Selection (dual-SIM only) ──────────────────────────────────────
        setupSimSelection(view)
    }

    // ── SIM picker UI ──────────────────────────────────────────────────────────

    private fun setupSimSelection(view: View) {
        val cardSimSelection    = view.findViewById<CardView>(R.id.cardSimSelection)
        val tvCallSettingsHeader = view.findViewById<TextView>(R.id.tvCallSettingsHeader)
        val tvCurrentSim        = view.findViewById<TextView>(R.id.tvCurrentSimSelection)
        val llSimButtons        = view.findViewById<LinearLayout>(R.id.llSimButtons)

        val accounts = SimManager.getAccounts(requireContext())

        // Only show this section on dual-SIM (2+ accounts)
        if (accounts.size < 2) return

        cardSimSelection.visibility    = View.VISIBLE
        tvCallSettingsHeader.visibility = View.VISIBLE

        // Update subtitle with currently saved selection
        tvCurrentSim.text = SimManager.getSelectedSummary(requireContext())

        // Build one button per SIM + "Ask Every Time"
        llSimButtons.removeAllViews()

        // "Ask Every Time" option (index = -1)
        addSimButton(
            container    = llSimButtons,
            label        = "Ask Every Time",
            sublabel     = "System will show SIM chooser on each call",
            isSelected   = SimManager.getSelectedIndex(requireContext()) == SimManager.INDEX_SYSTEM_DEFAULT,
            onClick      = {
                SimManager.saveSelectedIndex(requireContext(), SimManager.INDEX_SYSTEM_DEFAULT)
                tvCurrentSim.text = "Ask Every Time"
                refreshSimButtons(llSimButtons, accounts, tvCurrentSim, SimManager.INDEX_SYSTEM_DEFAULT)
                Toast.makeText(requireContext(), "SIM: Ask Every Time", Toast.LENGTH_SHORT).show()
            }
        )

        // One button for each SIM
        accounts.forEachIndexed { idx, handle ->
            val label    = SimManager.getLabel(requireContext(), handle, "SIM ${idx + 1}")
            val simLabel = "SIM ${idx + 1}  —  $label"
            addSimButton(
                container  = llSimButtons,
                label      = "$simLabel",
                sublabel   = "All calls will go through this SIM automatically",
                isSelected = SimManager.getSelectedIndex(requireContext()) == idx,
                onClick    = {
                    SimManager.saveSelectedIndex(requireContext(), idx)
                    tvCurrentSim.text = simLabel
                    refreshSimButtons(llSimButtons, accounts, tvCurrentSim, idx)
                    Toast.makeText(requireContext(), "Calls will use $simLabel", Toast.LENGTH_SHORT).show()
                }
            )
        }
    }

    /**
     * Rebuilds SIM buttons after selection changes, so the highlighted state updates.
     */
    private fun refreshSimButtons(
        container   : LinearLayout,
        accounts    : List<android.telecom.PhoneAccountHandle>,
        tvCurrentSim: TextView,
        selectedIdx : Int
    ) {
        container.removeAllViews()

        addSimButton(
            container  = container,
            label      = "Ask Every Time",
            sublabel   = "System will show SIM chooser on each call",
            isSelected = selectedIdx == SimManager.INDEX_SYSTEM_DEFAULT,
            onClick    = {
                SimManager.saveSelectedIndex(requireContext(), SimManager.INDEX_SYSTEM_DEFAULT)
                tvCurrentSim.text = "Ask Every Time"
                refreshSimButtons(container, accounts, tvCurrentSim, SimManager.INDEX_SYSTEM_DEFAULT)
                Toast.makeText(requireContext(), "SIM: Ask Every Time", Toast.LENGTH_SHORT).show()
            }
        )

        accounts.forEachIndexed { idx, handle ->
            val label    = SimManager.getLabel(requireContext(), handle, "SIM ${idx + 1}")
            val simLabel = "SIM ${idx + 1}  —  $label"
            addSimButton(
                container  = container,
                label      = "$simLabel",
                sublabel   = "All calls will go through this SIM automatically",
                isSelected = selectedIdx == idx,
                onClick    = {
                    SimManager.saveSelectedIndex(requireContext(), idx)
                    tvCurrentSim.text = simLabel
                    refreshSimButtons(container, accounts, tvCurrentSim, idx)
                    Toast.makeText(requireContext(), "Calls will use $simLabel", Toast.LENGTH_SHORT).show()
                }
            )
        }
    }

    /**
     * Programmatically creates a SIM choice row and appends it to [container].
     * Selected state is shown with a blue highlight border and bold text.
     */
    private fun addSimButton(
        container : LinearLayout,
        label     : String,
        sublabel  : String,
        isSelected: Boolean,
        onClick   : () -> Unit
    ) {
        val ctx = requireContext()
        val density = ctx.resources.displayMetrics.density

        // Outer row container
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(
                (14 * density).toInt(), (12 * density).toInt(),
                (14 * density).toInt(), (12 * density).toInt()
            )
            val margin = (0 * density).toInt()
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, (6 * density).toInt(), 0, 0) }
            layoutParams = lp

            // Highlight selected option
            background = if (isSelected)
                ContextCompat.getDrawable(ctx, R.drawable.bg_neu_btn_blue)
            else
                ContextCompat.getDrawable(ctx, R.drawable.bg_search_dark)

            isClickable = true
            isFocusable = true
        }

        // Text column
        val textCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val tvLabel = TextView(ctx).apply {
            text = label
            textSize = 14f
            setTypeface(typeface, if (isSelected) Typeface.BOLD else Typeface.NORMAL)
            setTextColor(if (isSelected) 0xFFFFFFFF.toInt() else 0xFF1A1A1A.toInt())
            setPadding(0, 0, 0, (2 * density).toInt())
        }

        val tvSub = TextView(ctx).apply {
            text = sublabel
            textSize = 11f
            setTextColor(if (isSelected) 0xCCFFFFFF.toInt() else 0xFF9CA3AF.toInt())
        }

        textCol.addView(tvLabel)
        textCol.addView(tvSub)

        // Checkmark indicator
        val tvCheck = TextView(ctx).apply {
            text = if (isSelected) "✓" else ""
            textSize = 16f
            setTextColor(0xFFFFFFFF.toInt())
            setPadding((8 * density).toInt(), 0, 0, 0)
        }

        row.addView(textCol)
        row.addView(tvCheck)
        row.setOnClickListener { onClick() }

        container.addView(row)
    }
}