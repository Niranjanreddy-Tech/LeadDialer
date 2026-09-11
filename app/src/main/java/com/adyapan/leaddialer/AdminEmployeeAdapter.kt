package com.adyapan.leaddialer

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView

class AdminEmployeeAdapter(
    private val showEditButton    : Boolean = true,
    private val onClick           : (EmployeeSummary) -> Unit,
    private val onEditClick       : (EmployeeSummary) -> Unit,
    private val onMessageClick    : (EmployeeSummary) -> Unit = {},
    private val onSetTargetClick  : (EmployeeSummary) -> Unit = {},
    private val onAttendanceClick : (EmployeeSummary) -> Unit = {},
    private val onTlAssign        : (emp: EmployeeSummary, tl: TeamLeaderManager.TeamLeader?) -> Unit = { _, _ -> }
) : ListAdapter<EmployeeSummary, AdminEmployeeAdapter.VH>(DIFF) {

    private var tlList: List<TeamLeaderManager.TeamLeader> = emptyList()
    private var statusMap: Map<String, Map<String, Any?>> = emptyMap()

    fun setTlList(list: List<TeamLeaderManager.TeamLeader>) {
        tlList = list
        notifyDataSetChanged()
    }

    fun setStatusMap(map: Map<String, Map<String, Any?>>) {
        statusMap = map
        notifyDataSetChanged()
    }

    inner class VH(view: View) : RecyclerView.ViewHolder(view) {
        val avatar        : TextView = view.findViewById(R.id.tvEmployeeAvatar)
        val name          : TextView = view.findViewById(R.id.tvEmployeeName)
        val email         : TextView = view.findViewById(R.id.tvEmployeeEmail)
        val statusView    : TextView = view.findViewById(R.id.tvEmployeeStatus)
        val tlBadge       : TextView = view.findViewById(R.id.tvTlBadge)
        val successRate   : TextView = view.findViewById(R.id.tvSuccessRate)
        val leads         : TextView = view.findViewById(R.id.tvLeadCount)
        val connected     : TextView = view.findViewById(R.id.tvConnectedCount)
        val interested    : TextView = view.findViewById(R.id.tvInterestedCount)
        val expected      : TextView = view.findViewById(R.id.tvExpectedSales)
        val adminTarget   : TextView = view.findViewById(R.id.tvAdminTarget)
        val rowAdminTarget: View     = view.findViewById(R.id.rowAdminTarget)
        val layoutTargetStatus: View = view.findViewById(R.id.layoutTargetStatus)
        val targetStatusText: TextView = view.findViewById(R.id.tvTargetStatusText)
        val targetBadge   : TextView = view.findViewById(R.id.tvTargetBadge)
        val btnEdit       : View     = view.findViewById(R.id.btnEditProfile)
        val btnMessage    : View     = view.findViewById(R.id.btnSendMessage)
        val btnViewLeads  : View     = view.findViewById(R.id.btnViewLeads)
        val btnAttendance : View     = view.findViewById(R.id.btnAttendance)
        val btnCall       : View?    = view.findViewById(R.id.btnCallEmployee)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_admin_employee, parent, false)
        return VH(view)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val emp = getItem(position)

        val initial = if (emp.employeeName.length >= 2) {
            emp.employeeName.substring(0, 2).uppercase()
        } else {
            emp.employeeName.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
        }
        holder.avatar.text     = initial
        holder.name.text       = emp.employeeName.replaceFirstChar { it.uppercase() }
        holder.email.text      = emp.userId

        // Bind Live Work Status (Active/Inactive)
        val statusData = statusMap[emp.userId]
        if (statusData != null) {
            val workStatus  = statusData["workStatus"] as? String ?: "active"
            val reason      = statusData["statusReason"] as? String ?: ""
            val changedAtMs = statusData["statusChangedAtMs"] as? Long ?: 0L

            if (workStatus == "inactive") {
                val timeStr = if (changedAtMs > 0L) {
                    val diffMins = ((System.currentTimeMillis() - changedAtMs) / 60000).toInt()
                    if (diffMins > 0) " (Since $diffMins min)" else ""
                } else ""
                holder.statusView.text = "🔴 Inactive: ${reason.ifBlank { "On break" }}$timeStr"
                holder.statusView.setTextColor(0xFFDC2626.toInt()) // Red
                holder.statusView.visibility = View.VISIBLE
            } else {
                holder.statusView.text = "🟢 Active"
                holder.statusView.setTextColor(0xFF16A34A.toInt()) // Green
                holder.statusView.visibility = View.VISIBLE
            }
        } else {
            holder.statusView.visibility = View.GONE
        }

        holder.leads.text      = emp.totalLeads.toString()
        holder.connected.text  = emp.connected.toString()
        holder.interested.text = emp.interested.toString()
        holder.expected.text   = emp.expectedSales.toString()

        // Success rate percentage
        holder.successRate.text = "${emp.successRate}%"
        if (emp.successRate > 10) {
            holder.successRate.setTextColor(0xFF34C759.toInt())
        } else {
            holder.successRate.setTextColor(0xFF6C6C70.toInt())
        }

        // TL Badge
        if (emp.tlName.isNotBlank()) {
            holder.tlBadge.text = "TL: ${emp.tlName}"
            holder.tlBadge.visibility = View.VISIBLE
        } else {
            holder.tlBadge.visibility = View.GONE
        }

        // Admin Daily Target button text
        if (emp.adminTarget > 0) {
            holder.adminTarget.text = "Target: ${emp.adminTarget}"
        } else {
            holder.adminTarget.text = "Set Target"
        }

        // Individual Target Achieved & Status Banner
        val hasTarget = emp.adminTarget > 0
        val hasAchieved = emp.expectedSales > 0
        if (hasTarget || hasAchieved) {
            holder.layoutTargetStatus.visibility = View.VISIBLE
            val isAchieved = hasTarget && emp.expectedSales >= emp.adminTarget
            if (isAchieved) {
                holder.layoutTargetStatus.setBackgroundResource(R.drawable.bg_target_status_achieved)
                holder.targetStatusText.text = "Admin Target: ${emp.adminTarget}  •  Achieved: ${emp.expectedSales}"
                holder.targetStatusText.setTextColor(0xFF166534.toInt())
                holder.targetBadge.visibility = View.VISIBLE
                holder.targetBadge.text = "✔ Achieved"
                holder.targetBadge.setBackgroundResource(R.drawable.bg_badge_achieved)
            } else if (hasTarget) {
                val pct = ((emp.expectedSales.toFloat() / emp.adminTarget) * 100).toInt().coerceIn(0, 100)
                holder.layoutTargetStatus.setBackgroundResource(R.drawable.bg_target_status)
                holder.targetStatusText.text = "Admin Target: ${emp.adminTarget}  •  Achieved: ${emp.expectedSales}"
                holder.targetStatusText.setTextColor(0xFF475569.toInt())
                holder.targetBadge.visibility = View.VISIBLE
                holder.targetBadge.text = "$pct%"
                holder.targetBadge.setBackgroundResource(R.drawable.bg_tl_badge)
            } else {
                holder.layoutTargetStatus.setBackgroundResource(R.drawable.bg_target_status)
                holder.targetStatusText.text = "Target Achieved: ${emp.expectedSales}  (Target not set)"
                holder.targetStatusText.setTextColor(0xFF475569.toInt())
                holder.targetBadge.visibility = View.GONE
            }
        } else {
            holder.layoutTargetStatus.visibility = View.GONE
        }

        // Click actions
        holder.itemView.setOnClickListener { onClick(emp) }
        holder.btnViewLeads.setOnClickListener { onClick(emp) }
        holder.btnMessage.setOnClickListener { onMessageClick(emp) }
        holder.btnAttendance.setOnClickListener { onAttendanceClick(emp) }
        holder.btnCall?.setOnClickListener {
            // Use employee's personal phone number (from Firestore users collection)
            val phone = emp.personalPhone.filter { it.isDigit() || it == '+' }
                .let { if (it.startsWith("+")) it else it.filter { c -> c.isDigit() } }
            val digits = phone.filter { it.isDigit() }
            if (digits.length >= 10) {
                try {
                    val intent = android.content.Intent(
                        android.content.Intent.ACTION_DIAL,
                        android.net.Uri.parse("tel:$phone")
                    ).apply {
                        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    holder.itemView.context.startActivity(intent)
                } catch (e: Exception) {
                    android.widget.Toast.makeText(
                        holder.itemView.context,
                        "Cannot place call: ${e.message}",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            } else {
                android.widget.Toast.makeText(
                    holder.itemView.context,
                    "No phone number saved for ${emp.employeeName}. Ask them to update their profile.",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        }
        holder.rowAdminTarget.setOnClickListener { onSetTargetClick(emp) }

        if (showEditButton) {
            holder.btnEdit.visibility = View.VISIBLE
            holder.btnEdit.setOnClickListener { onEditClick(emp) }
        } else {
            holder.btnEdit.visibility = View.GONE
        }
    }

    companion object {
        val DIFF = object : DiffUtil.ItemCallback<EmployeeSummary>() {
            override fun areItemsTheSame(a: EmployeeSummary, b: EmployeeSummary) =
                a.userId == b.userId
            override fun areContentsTheSame(a: EmployeeSummary, b: EmployeeSummary) =
                a == b
        }
    }
}
