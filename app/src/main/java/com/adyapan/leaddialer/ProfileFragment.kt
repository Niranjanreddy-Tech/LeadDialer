package com.adyapan.leaddialer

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

class ProfileFragment : Fragment() {

    private lateinit var tvName          : TextView
    private lateinit var tvDesignation   : TextView
    private lateinit var tvEmail         : TextView
    private lateinit var tvInitials      : TextView
    private lateinit var tvEmpId         : TextView
    private lateinit var tvDepartment    : TextView
    private lateinit var tvManager       : TextView
    private lateinit var tvPhone         : TextView
    private lateinit var tvLocation      : TextView
    private lateinit var tvProfileDoj    : TextView
    private lateinit var btnEditPersonal : ImageButton

    private var currentProfile: UserProfile? = null

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        val view = inflater.inflate(R.layout.fragment_profile, container, false)

        tvName          = view.findViewById(R.id.tvProfileName)
        tvDesignation   = view.findViewById(R.id.tvProfileDesignation)
        tvEmail         = view.findViewById(R.id.tvProfileEmail)
        tvInitials      = view.findViewById(R.id.tvProfileInitials)
        tvEmpId         = view.findViewById(R.id.tvProfileEmpId)
        tvDepartment    = view.findViewById(R.id.tvProfileDepartment)
        tvManager       = view.findViewById(R.id.tvProfileManager)
        tvPhone         = view.findViewById(R.id.tvProfilePhone)
        tvLocation      = view.findViewById(R.id.tvProfileLocation)
        tvProfileDoj    = view.findViewById(R.id.tvProfileDoj)
        btnEditPersonal = view.findViewById(R.id.btnEditPersonal)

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

                    tvName.text        = displayName
                    tvInitials.text    = displayName.take(2).uppercase()
                    tvEmail.text       = profile.email.ifBlank { defaultEmail }
                    tvPhone.text       = profile.phone.ifBlank { "Not provided" }
                    tvDesignation.text = profile.designation.ifBlank { "Employee" }
                    tvEmpId.text       = profile.employeeId.ifBlank { "N/A" }
                    tvDepartment.text  = profile.department.ifBlank { "N/A" }
                    tvManager.text     = profile.reportingManager.ifBlank { "N/A" }
                    tvLocation.text    = profile.workLocation.ifBlank { "N/A" }
                    tvProfileDoj.text  = profile.dateOfJoining.ifBlank { "Not Set" }
                }
            }
        }

        btnEditPersonal.setOnClickListener {
            showEditPersonalDialog(uid, defaultEmail, defaultName)
        }

        return view
    }

    // ── Edit personal info dialog ─────────────────────────────────────
    private fun showEditPersonalDialog(uid: String, fallbackEmail: String, fallbackName: String) {
        val dialog = BottomSheetDialog(requireContext())
        val view   = layoutInflater.inflate(R.layout.dialog_manage_employee_profile, null)
        dialog.setContentView(view)

        view.findViewById<TextView>(R.id.tvManageProfileTitle).text = "Edit Personal Info"

        val etName = view.findViewById<EditText>(R.id.etManageEmpId)
        etName.hint = "Full Name"
        val etPhone = view.findViewById<EditText>(R.id.etManagePhone)
        etPhone.hint = "Phone Number"

        // Hide admin-only fields in employee self-edit sheet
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

        etName.setText(currentProfile?.name?.ifBlank { fallbackName } ?: fallbackName)
        etPhone.setText(currentProfile?.phone ?: "")

        val btnSave = view.findViewById<Button>(R.id.btnSaveProfile)
        btnSave.setOnClickListener {
            val newName = etName.text.toString().trim()
            val newPhone = etPhone.text.toString().trim()
            if (newName.isBlank()) {
                etName.error = "Name cannot be empty"
                etName.requestFocus()
                return@setOnClickListener
            }

            btnSave.isEnabled = false
            btnSave.text = "Saving..."

            lifecycleScope.launch {
                val updated = currentProfile?.copy(
                    uid   = uid,
                    name  = newName,
                    email = currentProfile?.email?.ifBlank { fallbackEmail } ?: fallbackEmail,
                    phone = newPhone
                ) ?: UserProfile(
                    uid   = uid,
                    name  = newName,
                    email = fallbackEmail,
                    phone = newPhone
                )
                val ok = FirestoreSource.saveUserProfile(updated)
                if (ok) {
                    currentProfile = updated
                    try {
                        val profileUpdates = com.google.firebase.auth.UserProfileChangeRequest.Builder()
                            .setDisplayName(newName)
                            .build()
                        FirebaseAuth.getInstance().currentUser?.updateProfile(profileUpdates)?.await()
                    } catch (e: Exception) {
                        android.util.Log.e("ProfileFragment", "updateProfile error: ${e.message}")
                    }
                    try {
                        if (isAdded) {
                            LoginPage.getEncryptedPrefs(requireContext()).edit()
                                .putString(LoginPage.KEY_EMPLOYEE_NAME, newName)
                                .apply()
                        }
                    } catch (_: Exception) { }

                    if (isAdded) {
                        tvName.text     = newName
                        tvInitials.text = newName.take(2).uppercase()
                        tvPhone.text    = newPhone.ifBlank { "Not provided" }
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
        dialog.show()
    }
}
