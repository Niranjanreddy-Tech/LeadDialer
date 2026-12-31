const { initializeApp }  = require("firebase-admin/app");
const { getFirestore }   = require("firebase-admin/firestore");
const { getMessaging }   = require("firebase-admin/messaging");
const { getDatabase }    = require("firebase-admin/database");
const { getRemoteConfig } = require("firebase-admin/remote-config");
const { FieldValue }     = require("firebase-admin/firestore");

const { onDocumentCreated, onDocumentUpdated, onDocumentWritten } = require("firebase-functions/v2/firestore");
const { onSchedule }     = require("firebase-functions/v2/scheduler");

initializeApp();

// ─────────────────────────────────────────────────────────────────────────────
// Cross-Platform FCM Notification Helpers (Android + iOS APNs)
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Extracts all unique, non-empty FCM tokens from a user document data.
 * Checks both `fcmToken` (String) and `fcmTokens` (Array of Strings).
 */
function extractUserTokens(userDocData) {
    if (!userDocData) return [];
    const tokens = [];
    if (userDocData.fcmToken && typeof userDocData.fcmToken === "string" && userDocData.fcmToken.trim().length > 0) {
        tokens.push(userDocData.fcmToken.trim());
    }
    if (Array.isArray(userDocData.fcmTokens)) {
        userDocData.fcmTokens.forEach((t) => {
            if (t && typeof t === "string" && t.trim().length > 0) {
                tokens.push(t.trim());
            }
        });
    }
    return Array.from(new Set(tokens));
}

/**
 * Builds a cross-platform FCM multicast message with full Android and iOS APNs payloads.
 */
function buildMulticastMessage(tokens, title, body, data = {}) {
    const uniqueTokens = Array.from(new Set(tokens.filter((t) => t && typeof t === "string" && t.trim().length > 0)));
    return {
        tokens: uniqueTokens,
        notification: {
            title: title,
            body: body,
        },
        data: Object.assign({}, data, {
            title: String(title),
            body: String(body),
        }),
        android: {
            priority: "high",
            notification: {
                title: title,
                body: body,
                sound: "default",
                channelId: "leaddialer_message_channel",
                priority: "high",
                defaultSound: true,
                defaultVibrateTimings: true,
            },
        },
        apns: {
            headers: {
                "apns-priority": "10",
            },
            payload: {
                aps: {
                    alert: {
                        title: title,
                        body: body,
                    },
                    sound: "default",
                    badge: 1,
                    contentAvailable: true,
                },
            },
        },
    };
}

/**
 * Sends a cross-platform notification to an array of tokens in chunks of 500.
 */
async function sendCrossPlatformMulticast(tokens, title, body, data = {}) {
    const msg = buildMulticastMessage(tokens, title, body, data);
    if (msg.tokens.length === 0) {
        console.log("sendCrossPlatformMulticast: No valid tokens provided.");
        return { successCount: 0, failureCount: 0 };
    }

    let totalSuccess = 0;
    let totalFailure = 0;
    const CHUNK_SIZE = 500;

    for (let i = 0; i < msg.tokens.length; i += CHUNK_SIZE) {
        const chunk = msg.tokens.slice(i, i + CHUNK_SIZE);
        const chunkMsg = Object.assign({}, msg, { tokens: chunk });
        try {
            const resp = await getMessaging().sendEachForMulticast(chunkMsg);
            totalSuccess += resp.successCount;
            totalFailure += resp.failureCount;
        } catch (e) {
            console.error("sendCrossPlatformMulticast chunk error:", e);
        }
    }
    console.log(`sendCrossPlatformMulticast [${title}]: ${totalSuccess} sent, ${totalFailure} failed.`);
    return { successCount: totalSuccess, failureCount: totalFailure };
}

/**
 * Sends a cross-platform notification to a topic (e.g. "all_employees").
 */
async function sendCrossPlatformTopic(topic, title, body, data = {}) {
    const message = {
        topic: topic,
        notification: { title, body },
        data: Object.assign({}, data, { title: String(title), body: String(body) }),
        android: {
            priority: "high",
            notification: {
                title,
                body,
                sound: "default",
                channelId: "leaddialer_message_channel",
                priority: "high",
                defaultSound: true,
                defaultVibrateTimings: true,
            },
        },
        apns: {
            headers: { "apns-priority": "10" },
            payload: {
                aps: {
                    alert: { title, body },
                    sound: "default",
                    badge: 1,
                    contentAvailable: true,
                },
            },
        },
    };
    try {
        await getMessaging().send(message);
        console.log(`Topic message sent to ${topic}: ${title}`);
    } catch (e) {
        console.error(`Topic message error for ${topic}:`, e);
    }
}

/**
 * Fetches all active employee tokens across the entire users collection.
 */
async function getAllEmployeeTokens() {
    const snap = await getFirestore().collection("users").get();
    const allTokens = [];
    snap.docs.forEach((d) => {
        allTokens.push(...extractUserTokens(d.data()));
    });
    return Array.from(new Set(allTokens));
}

/**
 * Fetches all admin and HR tokens.
 */
async function getAdminAndHrTokens() {
    const firestore = getFirestore();
    const adminSnap = await firestore.collection("admins").get();
    const adminUids = new Set(adminSnap.docs.map((d) => d.id));

    const usersSnap = await firestore.collection("users").get();
    const tokens = [];

    usersSnap.docs.forEach((doc) => {
        const data = doc.data();
        const role = (data.role || "").toLowerCase();
        if (adminUids.has(doc.id) || role === "admin" || role === "hr") {
            tokens.push(...extractUserTokens(data));
        }
    });

    return Array.from(new Set(tokens));
}

// ─────────────────────────────────────────────────────────────────────────────
// 1. Send notification when a new chat message arrives
// ─────────────────────────────────────────────────────────────────────────────
exports.sendNotificationOnMessage = onDocumentCreated(
    "messages/{userId}/inbox/{messageId}",
    async (event) => {
        try {
            const messageData = event.data.data();
            const userId      = event.params.userId;

            const userDoc = await getFirestore().collection("users").doc(userId).get();
            if (!userDoc.exists) return null;

            const tokens = extractUserTokens(userDoc.data());
            if (tokens.length === 0) return null;

            const title = "New Message";
            const body = messageData.text || "You received a new message";

            await sendCrossPlatformMulticast(tokens, title, body, {
                type: "CHAT_MESSAGE",
                messageId: event.params.messageId,
                userId: userId,
            });
            console.log("Chat notification sent to:", userId);
            return null;
        } catch (error) {
            console.error("sendNotificationOnMessage ERROR:", error);
            return null;
        }
    }
);

// ─────────────────────────────────────────────────────────────────────────────
// 2. Send notification to ALL admins when employee applies for leave
// ─────────────────────────────────────────────────────────────────────────────
exports.sendNotificationOnLeaveApply = onDocumentCreated(
    "leaveRequests/{leaveId}",
    async (event) => {
        try {
            const leave        = event.data.data();
            const leaveId      = event.params.leaveId;

            const employeeName = leave.employeeName || "An employee";
            const leaveType    = leave.leaveType    || "leave";
            const fromDate     = leave.fromDate     || "";
            const toDate       = leave.toDate       || "";
            const subject      = leave.subject      || "Leave Request";

            const notifTitle = "🗓️ New Leave Request";
            const notifBody  = `${employeeName} applied for ${leaveType} (${fromDate} to ${toDate}). Subject: ${subject}`;

            const adminTokens = await getAdminAndHrTokens();
            if (adminTokens.length === 0) {
                console.log("No valid admin tokens found.");
                return null;
            }

            await sendCrossPlatformMulticast(adminTokens, notifTitle, notifBody, {
                type: "LEAVE_REQUEST",
                leaveId: leaveId,
                employeeName: employeeName,
                leaveType: leaveType,
                fromDate: fromDate,
                toDate: toDate,
                subject: subject,
            });
            return null;
        } catch (error) {
            console.error("sendNotificationOnLeaveApply ERROR:", error);
            return null;
        }
    }
);

// ─────────────────────────────────────────────────────────────────────────────
// 3. Notify employee when admin updates leave status (Approved / Rejected)
// ─────────────────────────────────────────────────────────────────────────────
exports.sendNotificationOnLeaveStatusUpdate = onDocumentUpdated(
    "leaveRequests/{leaveId}",
    async (event) => {
        try {
            const before  = event.data.before.data();
            const after   = event.data.after.data();
            const leaveId = event.params.leaveId;

            if (before.status === after.status) return null;

            const newStatus       = after.status;
            const employeeUid     = after.uid;
            const leaveType       = after.leaveType       || "leave";
            const rejectionReason = after.rejectionReason || "";

            if (!employeeUid) {
                console.log("No employee UID in leave document.");
                return null;
            }

            let notifTitle = "";
            let notifBody  = "";

            if (newStatus === "Approved") {
                notifTitle = "✅ Leave Approved";
                notifBody  = `Your ${leaveType} request has been approved.`;
            } else if (newStatus === "Rejected") {
                notifTitle = "❌ Leave Rejected";
                notifBody  = rejectionReason
                    ? `Your ${leaveType} request was rejected. Reason: ${rejectionReason}`
                    : `Your ${leaveType} request has been rejected.`;
            } else {
                return null;
            }

            const userDoc = await getFirestore().collection("users").doc(employeeUid).get();
            if (!userDoc.exists) {
                console.log("Employee doc not found:", employeeUid);
                return null;
            }

            const tokens = extractUserTokens(userDoc.data());
            if (tokens.length === 0) {
                console.log("Employee FCM tokens missing:", employeeUid);
                return null;
            }

            await sendCrossPlatformMulticast(tokens, notifTitle, notifBody, {
                type: "LEAVE_STATUS_UPDATE",
                leaveId: leaveId,
                status: newStatus,
                reason: rejectionReason,
            });
            console.log(`Leave status notification sent to employee: ${employeeUid} (${newStatus})`);
            return null;
        } catch (error) {
            console.error("sendNotificationOnLeaveStatusUpdate ERROR:", error);
            return null;
        }
    }
);

// ─────────────────────────────────────────────────────────────────────────────
// 4. CLEANUP: Directly delete non-sales leads older than 7 days from RTDB
//    Runs every Sunday at 00:00 IST (18:30 UTC)
//    COST OPTIMIZED: Zero Firestore writes, zero duplicate RTDB downloads.
// ─────────────────────────────────────────────────────────────────────────────
exports.archiveOldLeads = onSchedule(
    { schedule: "30 18 * * 0", timeZone: "Asia/Kolkata" },
    async (_event) => {
        const db        = getDatabase();
        const ONE_WEEK  = 7 * 24 * 60 * 60 * 1000;
        const cutoff    = Date.now() - ONE_WEEK;

        console.log("archiveOldLeads: starting cleanup. Cutoff =", new Date(cutoff).toISOString());

        const snapshot = await db.ref("rtdb_leads").once("value");
        if (!snapshot.exists()) {
            console.log("archiveOldLeads: rtdb_leads is empty. Nothing to do.");
            return;
        }

        const rtdbUpdates    = {};
        const counterUpdates = {};
        let totalDeleted     = 0;

        snapshot.forEach((userNode) => {
            const uid = userNode.key;
            let total = 0, connected = 0, interested = 0, pending = 0, salesDone = 0;

            userNode.forEach((leadNode) => {
                const leadId = leadNode.key;
                const lead   = leadNode.val() || {};

                const isSales = lead.salesDone === true ||
                    lead.status === "Sale Done" ||
                    lead.status === "Sales Done";

                // Check calledAt, updatedAt, or createdAt
                const timestamp = Number(lead.calledAt || lead.updatedAt || lead.createdAt || 0);

                // If non-sales lead is older than 7 days, mark for direct deletion
                if (!isSales && timestamp > 0 && timestamp < cutoff) {
                    rtdbUpdates[`rtdb_leads/${uid}/${leadId}`] = null;
                    totalDeleted++;
                } else {
                    total++;
                    const status = (lead.status || "").trim();
                    const called = Number(lead.calledAt || 0);
                    const isCalled = called > 0 || (status && status !== "Pending");
                    if (isCalled) {
                        if (status === "Interested" || status === "Connected") connected++;
                        if (status === "Interested") interested++;
                    } else {
                        pending++;
                    }
                    if (isSales) salesDone++;
                }
            });

            counterUpdates[`rtdb_counters/${uid}/total`]      = total;
            counterUpdates[`rtdb_counters/${uid}/connected`]  = connected;
            counterUpdates[`rtdb_counters/${uid}/interested`] = interested;
            counterUpdates[`rtdb_counters/${uid}/pending`]    = pending;
            counterUpdates[`rtdb_counters/${uid}/salesDone`]  = salesDone;
        });

        if (totalDeleted === 0) {
            console.log("archiveOldLeads: no leads older than 7 days found. Done.");
            return;
        }

        console.log(`archiveOldLeads: deleting ${totalDeleted} leads directly from RTDB...`);

        // Delete from RTDB in chunks of 400 (bypasses Firestore completely — saves writes and reads)
        const allKeys = Object.keys(rtdbUpdates);
        const CHUNK_SIZE = 400;
        for (let i = 0; i < allKeys.length; i += CHUNK_SIZE) {
            const chunkKeys = allKeys.slice(i, i + CHUNK_SIZE);
            const chunkUpdates = {};
            chunkKeys.forEach((k) => { chunkUpdates[k] = null; });
            await db.ref().update(chunkUpdates);
        }

        // Update counters in one single network call (NO re-downloading from RTDB!)
        if (Object.keys(counterUpdates).length > 0) {
            await db.ref().update(counterUpdates);
            console.log("archiveOldLeads: counters refreshed in-memory.");
        }

        console.log(`archiveOldLeads: DONE. Deleted ${totalDeleted} leads directly. Zero Firestore costs.`);
    }
);

// ─────────────────────────────────────────────────────────────────────────────
// 5. Send FCM notification when admin publishes an announcement
//    Supports announcements from both Flutter and Android
//    Sends to both Android and iOS APNs directly
// ─────────────────────────────────────────────────────────────────────────────
exports.sendAnnouncementNotification = onDocumentCreated(
    "announcements/{announcementId}",
    async (event) => {
        try {
            const data           = event.data.data();
            const announcementId = event.params.announcementId;

            const text = (data.text || data.description || data.message || "").trim();
            if (!text) {
                console.log("sendAnnouncementNotification: empty text, skipping.");
                return null;
            }

            const rawTitle = (data.title || "").trim();
            const title    = rawTitle ? `📢 ${rawTitle}` : "📢 Announcement";

            // COST FIX: Use topic-only (zero Firestore reads) instead of
            // getAllEmployeeTokens() which read the entire users collection.
            // All devices subscribe to 'all_employees' topic on login.
            await sendCrossPlatformTopic("all_employees", title, text, {
                type: "announcement",
                announcementId: announcementId,
                title: title,
                text: text,
            });

            console.log(`Announcement notification broadcasted for ID: ${announcementId}`);
            return null;
        } catch (error) {
            console.error("sendAnnouncementNotification ERROR:", error);
            return null;
        }
    }
);

// ─────────────────────────────────────────────────────────────────────────────
// 6. Notify specific employee when admin assigns a target
//    Fires on users/{userId} when adminTarget is updated
// ─────────────────────────────────────────────────────────────────────────────
exports.sendNotificationOnTargetSet = onDocumentUpdated(
    "users/{userId}",
    async (event) => {
        try {
            const before = event.data.before.data();
            const after  = event.data.after.data();
            const userId = event.params.userId;

            const oldTarget = Number(before.adminTarget || 0);
            const newTarget = Number(after.adminTarget || 0);

            // Only notify if target changed to a positive number
            if (newTarget <= 0 || oldTarget === newTarget) {
                return null;
            }

            const tokens = extractUserTokens(after);
            if (tokens.length === 0) {
                console.log(`No tokens for user ${userId} to send target notification.`);
                return null;
            }

            const title = "🎯 Target Assigned";
            const body  = `Admin has assigned you a target of ${newTarget} leads for today.`;

            await sendCrossPlatformMulticast(tokens, title, body, {
                type: "TARGET_ASSIGNED",
                userId: userId,
                target: String(newTarget),
            });
            console.log(`Target notification sent to user ${userId} (${newTarget})`);
            return null;
        } catch (error) {
            console.error("sendNotificationOnTargetSet ERROR:", error);
            return null;
        }
    }
);

// ─────────────────────────────────────────────────────────────────────────────
// 7. Broadcast notification to all employees when Thought of the Day is published
//    Fires on settings/thoughtOfTheDay
// ─────────────────────────────────────────────────────────────────────────────
exports.sendNotificationOnThoughtOfTheDay = onDocumentWritten(
    "settings/thoughtOfTheDay",
    async (event) => {
        try {
            if (!event.data.after.exists) return null;
            const before = event.data.before.exists ? event.data.before.data() : {};
            const after  = event.data.after.data();

            const newText = (after.text || "").trim();
            const oldText = (before.text || "").trim();
            const author  = (after.author || "Adyapan Team").trim();

            if (!newText || newText === oldText) {
                return null;
            }

            const title = "💡 Thought of the Day";
            const body  = `"${newText}" — ${author}`;

            // COST FIX: Use topic-only (zero Firestore reads) instead of
            // getAllEmployeeTokens() which read the entire users collection.
            await sendCrossPlatformTopic("all_employees", title, body, {
                type: "THOUGHT_OF_THE_DAY",
                text: newText,
                author: author,
            });

            console.log("Thought of the day notification broadcasted.");
            return null;
        } catch (error) {
            console.error("sendNotificationOnThoughtOfTheDay ERROR:", error);
            return null;
        }
    }
);

// ─────────────────────────────────────────────────────────────────────────────
// 8. SERVER-SIDE ATTENDANCE RULES (No Play Store / App Store update needed!)
//    Reads Firebase Remote Config template directly and updates newly created
//    attendance docs from OLD app builds in real time.
// ─────────────────────────────────────────────────────────────────────────────
const ATTENDANCE_RC_CACHE_TTL_MS = 60 * 1000; // 1 minute cache
let attendanceRcCache = {
    fetchedAt: 0,
    config: null,
};

function parseTimeToSeconds(timeStr, fallbackSeconds) {
    if (!timeStr || typeof timeStr !== "string") return fallbackSeconds;
    const cleaned = timeStr.trim();
    if (!cleaned) return fallbackSeconds;
    const parts = cleaned.split(":");
    if (parts.length < 2) return fallbackSeconds;
    const h = Number(parts[0].trim());
    const m = Number(parts[1].trim());
    const s = parts.length > 2 ? Number(parts[2].trim()) : 0;
    if (
        !Number.isInteger(h) || !Number.isInteger(m) || !Number.isInteger(s) ||
        h < 0 || h > 23 || m < 0 || m > 59 || s < 0 || s > 59
    ) {
        return fallbackSeconds;
    }
    return h * 3600 + m * 60 + s;
}

function getTemplateString(params, key) {
    const param = params && params[key];
    const raw = param && param.defaultValue && param.defaultValue.value;
    return typeof raw === "string" ? raw.trim() : "";
}

async function getAttendanceRemoteConfig() {
    const now = Date.now();
    if (attendanceRcCache.config && (now - attendanceRcCache.fetchedAt) < ATTENDANCE_RC_CACHE_TTL_MS) {
        return attendanceRcCache.config;
    }

    const fallback = attendanceRcCache.config || {
        startTime: "11:15",
        cutoffTime: "11:15",
        graceMinutes: 0,
        halfDayTime: "13:00",
        lateMarkingEnabled: true,
    };

    try {
        const template = await getRemoteConfig().getTemplate();
        const params = template.parameters || {};

        const startTime = getTemplateString(params, "attendance_start_time") || "11:15";
        // Fallback to attendance_start_time if attendance_cutoff_time is missing/empty
        const cutoffTime = getTemplateString(params, "attendance_cutoff_time") || startTime;
        const rawGrace = getTemplateString(params, "attendance_grace_period");
        const parsedGrace = rawGrace !== "" ? Number(rawGrace) : 0;
        const graceMinutes = Number.isFinite(parsedGrace) && parsedGrace >= 0 ? Math.floor(parsedGrace) : 0;
        const halfDayTime = getTemplateString(params, "half_day_time") || "13:00";
        const rawLate = getTemplateString(params, "late_marking_enabled").toLowerCase();
        const lateMarkingEnabled = rawLate === "" ? true : rawLate !== "false";

        const config = { startTime, cutoffTime, graceMinutes, halfDayTime, lateMarkingEnabled };
        attendanceRcCache = { fetchedAt: now, config };
        return config;
    } catch (error) {
        console.error("getAttendanceRemoteConfig ERROR:", error);
        return fallback;
    }
}

function evaluateAttendanceStatus(timeStr, cfg) {
    const totalSeconds = parseTimeToSeconds(timeStr, -1);
    if (totalSeconds < 0) return null;

    const cutoffSeconds = parseTimeToSeconds(cfg.cutoffTime, 11 * 3600 + 15 * 60);
    const graceEndSeconds = cutoffSeconds + (cfg.graceMinutes * 60);
    const halfDaySeconds = parseTimeToSeconds(cfg.halfDayTime, 13 * 3600);

    if (totalSeconds <= cutoffSeconds) return "Present";
    if (totalSeconds > halfDaySeconds) return "Half Day";
    if (totalSeconds <= graceEndSeconds) return "Present";
    return cfg.lateMarkingEnabled ? "Late" : "Present";
}

function evaluateIsLate(timeStr, cfg) {
    const totalSeconds = parseTimeToSeconds(timeStr, -1);
    if (totalSeconds < 0) return null;
    if (!cfg.lateMarkingEnabled) return false;

    const cutoffSeconds = parseTimeToSeconds(cfg.cutoffTime, 11 * 3600 + 15 * 60);
    const graceEndSeconds = cutoffSeconds + (cfg.graceMinutes * 60);
    return totalSeconds > graceEndSeconds;
}

exports.applyAttendanceRulesOnCheckIn = onDocumentCreated(
    "attendance/{userId}/dates/{dateId}",
    async (event) => {
        try {
            if (!event.data) return null;
            const data = event.data.data() || {};

            // Never override manual Admin attendance or already-checked-out early leave records
            if (data.manuallySet === true || data.earlyLeave === true) return null;
            if (!data.checkIn) return null;

            const cfg = await getAttendanceRemoteConfig();
            const computedStatus = evaluateAttendanceStatus(data.checkIn, cfg);
            if (!computedStatus || computedStatus === data.status) return null;

            await event.data.ref.update({
                status: computedStatus,
                ruleAppliedByServer: true,
                ruleAppliedAt: FieldValue.serverTimestamp(),
            });

            console.log(
                `applyAttendanceRulesOnCheckIn: ${event.params.userId}/${event.params.dateId} ` +
                `checkIn=${data.checkIn} ${data.status} -> ${computedStatus}`
            );
            return null;
        } catch (error) {
            console.error("applyAttendanceRulesOnCheckIn ERROR:", error);
            return null;
        }
    }
);

exports.applyAttendanceRulesOnPunchIn = onDocumentCreated(
    "attendance/{docId}",
    async (event) => {
        try {
            if (!event.data) return null;
            const data = event.data.data() || {};

            if (data.manuallySet === true || !data.punchInTime) return null;

            const cfg = await getAttendanceRemoteConfig();
            const computedIsLate = evaluateIsLate(data.punchInTime, cfg);
            if (typeof computedIsLate !== "boolean" || computedIsLate === data.isLate) return null;

            await event.data.ref.update({
                isLate: computedIsLate,
                ruleAppliedByServer: true,
                ruleAppliedAt: FieldValue.serverTimestamp(),
            });

            console.log(
                `applyAttendanceRulesOnPunchIn: ${event.params.docId} ` +
                `punchInTime=${data.punchInTime} isLate=${data.isLate} -> ${computedIsLate}`
            );
            return null;
        } catch (error) {
            console.error("applyAttendanceRulesOnPunchIn ERROR:", error);
            return null;
        }
    }
);

// ─────────────────────────────────────────────────────────────────────────────
// 9. AUTO-DELETE ANNOUNCEMENTS OLDER THAN 24 HOURS
//    Runs every hour so expired announcements are removed automatically.
// ─────────────────────────────────────────────────────────────────────────────
exports.cleanupExpiredAnnouncements = onSchedule(
    { schedule: "0 * * * *", timeZone: "Asia/Kolkata" },
    async (_event) => {
        try {
            const db = getFirestore();
            const cutoffMs = Date.now() - (24 * 60 * 60 * 1000);
            const snap = await db.collection("announcements").get();
            if (snap.empty) {
                console.log("cleanupExpiredAnnouncements: no announcements found.");
                return null;
            }

            const toDelete = [];
            for (const doc of snap.docs) {
                const data = doc.data() || {};
                const rawTs = data.createdAt ?? data.timestamp ?? null;
                let createdMs = 0;
                if (typeof rawTs === "number") {
                    createdMs = rawTs;
                } else if (rawTs && typeof rawTs.toMillis === "function") {
                    createdMs = rawTs.toMillis();
                } else if (doc.createTime && typeof doc.createTime.toMillis === "function") {
                    createdMs = doc.createTime.toMillis();
                }

                if (createdMs > 0 && createdMs < cutoffMs) {
                    toDelete.push(doc.ref);
                }
            }

            if (toDelete.length === 0) {
                console.log("cleanupExpiredAnnouncements: no expired announcements (>24h).");
                return null;
            }

            const CHUNK_SIZE = 400;
            for (let i = 0; i < toDelete.length; i += CHUNK_SIZE) {
                const batch = db.batch();
                toDelete.slice(i, i + CHUNK_SIZE).forEach((ref) => batch.delete(ref));
                await batch.commit();
            }

            console.log(`cleanupExpiredAnnouncements: deleted ${toDelete.length} expired announcement(s).`);
            return null;
        } catch (error) {
            console.error("cleanupExpiredAnnouncements ERROR:", error);
            return null;
        }
    }
);
