package com.adyapan.leaddialer

import android.app.DatePickerDialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

class ProfileFragment : Fragment() {

    private lateinit var tvName             : TextView
    private lateinit var tvDesignation      : TextView
    private lateinit var tvEmail            : TextView
    private lateinit var tvInitials         : TextView
    private lateinit var tvEmpId            : TextView
    private lateinit var tvDepartment       : TextView
    private lateinit var tvManager          : TextView
    private lateinit var tvPhone            : TextView
    private lateinit var tvLocation         : TextView
    private lateinit var tvProfileDoj       : TextView
    private lateinit var btnEditPersonal    : ImageButton
    private lateinit var btnEditWorkInfo    : ImageButton
    private lateinit var btnEditContactInfo : ImageButton

    private var currentProfile: UserProfile? = null

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        val view = inflater.inflate(R.layout.fragment_profile, container, false)

        tvName             = view.findViewById(R.id.tvProfileName)
        tvDesignation      = view.findViewById(R.id.tvProfileDesignation)
        tvEmail            = view.findViewById(R.id.tvProfileEmail)
        tvInitials         = view.findViewById(R.id.tvProfileInitials)
        tvEmpId            = view.findViewById(R.id.tvProfileEmpId)
        tvDepartment       = view.findViewById(R.id.tvProfileDepartment)
        tvManager          = view.findViewById(R.id.tvProfileManager)
        tvPhone            = view.findViewById(R.id.tvProfilePhone)
        tvLocation         = view.findViewById(R.id.tvProfileLocation)
        tvProfileDoj       = view.findViewById(R.id.tvProfileDoj)
        btnEditPersonal    = view.findViewById(R.id.btnEditPersonal)
        btnEditWorkInfo    = view.findViewById(R.id.btnEditWorkInfo)
        btnEditContactInfo = view.findViewById(R.id.btnEditContactInfo)

        val user = FirebaseAuth.getInstance().currentUser
        val uid  = user?.uid ?: return view

        val prefs        = LoginPage.getEncryptedPrefs(requireContext())
        val defaultEmail = user.email ?: prefs.getString(LoginPage.KEY_EMAIL, "Unknown") ?: "Unknown"
        var defaultName  = user.displayName?.takeIf { it.isNotBlank() }
            ?: defaultEmail.substringBefore("@").replaceFirstChar { it.uppercase() }

        tvEmail.text    = defaultEmail
        tvName.text     = defaultName
        tvInitials.text = defaultName.take(2).uppercase()

        lifecycleScope.launch {
            FirestoreSource.userProfileFlow(uid).collect { profile ->
                if (!isAdded) return@collect
                if (profile != null) {
                    currentProfile = profile
                    val displayName = profile.name.ifBlank { defaultName }
                    defaultName     = displayName

                    applyProfileToUi(profile, displayName, defaultEmail)
                }
            }
        }

        btnEditPersonal.setOnClickListener {
            showEditPersonalDialog(uid, defaultEmail, defaultName)
        }
        btnEditWorkInfo.setOnClickListener {
            showEditWorkInfoDialog(uid, defaultEmail, defaultName)
        }
        btnEditContactInfo.setOnClickListener {
            showEditContactDialog(uid, defaultEmail, defaultName)
        }

        return view
    }

    private fun applyProfileToUi(profile: UserProfile, displayName: String, fallbackEmail: String) {
        tvName.text        = displayName
        tvInitials.text    = displayName.take(2).uppercase()
        tvEmail.text       = profile.email.ifBlank { fallbackEmail }
        tvPhone.text       = profile.phone.ifBlank { "Not provided" }
        tvDesignation.text = profile.designation.ifBlank { "Employee" }
        tvEmpId.text       = profile.employeeId.ifBlank { "N/A" }
        tvDepartment.text  = profile.department.ifBlank { "N/A" }
        tvManager.text     = profile.reportingManager.ifBlank { "N/A" }
        tvLocation.text    = profile.workLocation.ifBlank { "N/A" }
        tvProfileDoj.text  = profile.dateOfJoining.ifBlank { "Not Set" }
    }

    private fun showEditPersonalDialog(uid: String, fallbackEmail: String, fallbackName: String) {
        val dialog = BottomSheetDialog(requireContext())
        val view   = layoutInflater.inflate(R.layout.dialog_manage_employee_profile, null)
        dialog.setContentView(view)

        view.findViewById<TextView>(R.id.tvManageProfileTitle).text = "Edit Personal Info"

        val etName  = view.findViewById<EditText>(R.id.etManageEmpId)
        etName.hint = "Full Name"
        val etPhone = view.findViewById<EditText>(R.id.etManagePhone)
        etPhone.hint = "Phone Number"

        hideAllOptionalFields(view)
        etPhone.visibility = View.VISIBLE

        etName.setText(currentProfile?.name?.ifBlank { fallbackName } ?: fallbackName)
        etPhone.setText(currentProfile?.phone ?: "")

        val btnSave = view.findViewById<Button>(R.id.btnSaveProfile)
        btnSave.setOnClickListener {
            val newName  = etName.text.toString().trim()
            val newPhone = etPhone.text.toString().trim()
            if (newName.isBlank()) {
                etName.error = "Name cannot be empty"
                etName.requestFocus()
                return@setOnClickListener
            }
            val updated = buildBaseProfile(uid, fallbackEmail, fallbackName).copy(
                name  = newName,
                phone = newPhone
            )
            saveAndApply(updated, fallbackEmail, btnSave, dialog, syncAuthName = true)
        }
        dialog.show()
    }

    private fun showEditWorkInfoDialog(uid: String, fallbackEmail: String, fallbackName: String) {
        val dialog = BottomSheetDialog(requireContext())
        val view   = layoutInflater.inflate(R.layout.dialog_manage_employee_profile, null)
        dialog.setContentView(view)

        view.findViewById<TextView>(R.id.tvManageProfileTitle).text = "Edit Work Information"

        val etEmpId       = view.findViewById<EditText>(R.id.etManageEmpId)
        val etDesignation = view.findViewById<EditText>(R.id.etManageDesignation)
        val etDepartment  = view.findViewById<EditText>(R.id.etManageDepartment)
        val etManager     = view.findViewById<EditText>(R.id.etManageManager)
        val tvDoj         = view.findViewById<TextView>(R.id.tvManageDateOfJoining)

        hideAllOptionalFields(view)
        etEmpId.hint = "Employee ID"
        etDesignation.visibility = View.VISIBLE
        etDepartment.visibility  = View.VISIBLE
        etManager.visibility     = View.VISIBLE
        tvDoj.visibility         = View.VISIBLE

        val base = buildBaseProfile(uid, fallbackEmail, fallbackName)
        etEmpId.setText(base.employeeId)
        etDesignation.setText(base.designation)
        etDepartment.setText(base.department)
        etManager.setText(base.reportingManager)

        var selectedDoj = base.dateOfJoining
        tvDoj.text = if (selectedDoj.isNotBlank()) "Date of Joining: $selectedDoj" else "Date of Joining (Tap to select)"
        val sdf = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
        tvDoj.setOnClickListener {
            val cal = Calendar.getInstance()
            try {
                if (selectedDoj.isNotBlank()) sdf.parse(selectedDoj)?.let { cal.time = it }
            } catch (_: Exception) {}
            DatePickerDialog(
                requireContext(),
                { _, y, m, d ->
                    cal.set(y, m, d)
                    selectedDoj = sdf.format(cal.time)
                    tvDoj.text = "Date of Joining: $selectedDoj"
                },
                cal.get(Calendar.YEAR),
                cal.get(Calendar.MONTH),
                cal.get(Calendar.DAY_OF_MONTH)
            ).show()
        }

        val btnSave = view.findViewById<Button>(R.id.btnSaveProfile)
        btnSave.setOnClickListener {
            val updated = base.copy(
                employeeId       = etEmpId.text.toString().trim(),
                designation      = etDesignation.text.toString().trim(),
                department       = etDepartment.text.toString().trim(),
                reportingManager = etManager.text.toString().trim(),
                dateOfJoining    = selectedDoj.trim()
            )
            saveAndApply(updated, fallbackEmail, btnSave, dialog, syncAuthName = false)
        }
        dialog.show()
    }

    private fun showEditContactDialog(uid: String, fallbackEmail: String, fallbackName: String) {
        val dialog = BottomSheetDialog(requireContext())
        val view   = layoutInflater.inflate(R.layout.dialog_manage_employee_profile, null)
        dialog.setContentView(view)

        view.findViewById<TextView>(R.id.tvManageProfileTitle).text = "Edit Contact Information"

        val etLocation = view.findViewById<EditText>(R.id.etManageEmpId)
        val etPhone    = view.findViewById<EditText>(R.id.etManagePhone)

        hideAllOptionalFields(view)
        etLocation.hint = "Work Location (e.g. Main Office)"
        etPhone.visibility = View.VISIBLE

        val base = buildBaseProfile(uid, fallbackEmail, fallbackName)
        etLocation.setText(base.workLocation)
        etPhone.setText(base.phone)

        val btnSave = view.findViewById<Button>(R.id.btnSaveProfile)
        btnSave.setOnClickListener {
            val updated = base.copy(
                phone        = etPhone.text.toString().trim(),
                workLocation = etLocation.text.toString().trim()
            )
            saveAndApply(updated, fallbackEmail, btnSave, dialog, syncAuthName = false)
        }
        dialog.show()
    }

    private fun hideAllOptionalFields(view: View) {
        view.findViewById<View>(R.id.etManagePhone)?.visibility         = View.GONE
        view.findViewById<View>(R.id.etManageDesignation)?.visibility   = View.GONE
        view.findViewById<View>(R.id.etManageDepartment)?.visibility    = View.GONE
        view.findViewById<View>(R.id.etManageManager)?.visibility       = View.GONE
        view.findViewById<View>(R.id.tvAssignLocationLabel)?.visibility = View.GONE
        view.findViewById<View>(R.id.spinnerLocation)?.visibility       = View.GONE
        view.findViewById<View>(R.id.tvManageDateOfBirth)?.visibility   = View.GONE
        view.findViewById<View>(R.id.tvManageDateOfJoining)?.visibility = View.GONE
        view.findViewById<View>(R.id.tvAssignTlLabel)?.visibility       = View.GONE
        view.findViewById<View>(R.id.spinnerTl)?.visibility             = View.GONE
        view.findViewById<View>(R.id.tvManageTls)?.visibility           = View.GONE
        view.findViewById<View>(R.id.btnDeleteProfile)?.visibility      = View.GONE
    }

    private fun buildBaseProfile(uid: String, fallbackEmail: String, fallbackName: String): UserProfile {
        return currentProfile?.copy(
            uid   = uid,
            email = currentProfile?.email?.ifBlank { fallbackEmail } ?: fallbackEmail,
            name  = currentProfile?.name?.ifBlank { fallbackName } ?: fallbackName
        ) ?: UserProfile(
            uid   = uid,
            name  = fallbackName,
            email = fallbackEmail
        )
    }

    private fun saveAndApply(
        updated: UserProfile,
        fallbackEmail: String,
        btnSave: Button,
        dialog: BottomSheetDialog,
        syncAuthName: Boolean
    ) {
        btnSave.isEnabled = false
        btnSave.text = "Saving..."

        lifecycleScope.launch {
            val ok = FirestoreSource.saveUserProfile(updated)
            if (ok) {
                currentProfile = updated
                if (syncAuthName) {
                    try {
                        val profileUpdates = com.google.firebase.auth.UserProfileChangeRequest.Builder()
                            .setDisplayName(updated.name)
                            .build()
                        FirebaseAuth.getInstance().currentUser?.updateProfile(profileUpdates)?.await()
                    } catch (e: Exception) {
                        android.util.Log.e("ProfileFragment", "updateProfile error: ${e.message}")
                    }
                    try {
                        if (isAdded) {
                            LoginPage.getEncryptedPrefs(requireContext()).edit()
                                .putString(LoginPage.KEY_EMPLOYEE_NAME, updated.name)
                                .putString("user_name", updated.name)
                                .apply()
                        }
                    } catch (_: Exception) {}
                }

                if (isAdded) {
                    applyProfileToUi(updated, updated.name, fallbackEmail)
                    Toast.makeText(requireContext(), "Profile updated", Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                }
            } else {
                if (isAdded) {
                    btnSave.isEnabled = true
                    btnSave.text = "Save Details"
                    Toast.makeText(
                        requireContext(),
                        "Failed to save profile. Please check internet connection.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }
}
