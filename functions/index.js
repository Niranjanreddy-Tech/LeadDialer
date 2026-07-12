const functions = require("firebase-functions");
const admin = require("firebase-admin");

admin.initializeApp();

// ─────────────────────────────────────────────────────────────────────────────
// 1. EXISTING: Send notification when a new chat message arrives
// ─────────────────────────────────────────────────────────────────────────────
exports.sendNotificationOnMessage = functions.firestore
    .document("messages/{userId}/inbox/{messageId}")
    .onCreate(async (snapshot, context) => {
        try {
            const messageData = snapshot.data();
            const userId = context.params.userId;

            const userDoc = await admin.firestore()
                .collection("users")
                .doc(userId)
                .get();

            if (!userDoc.exists) {
                console.log("User not found:", userId);
                return null;
            }

            const token = userDoc.data().fcmToken;
            if (!token) {
                console.log("FCM token missing for user:", userId);
                return null;
            }

            const payload = {
                notification: {
                    title: "New Message",
                    body: messageData.text || "You received a new message",
                },
                data: {
                    title: "New Message",
                    body: messageData.text || "",
                },
            };

            await admin.messaging().sendToDevice(token, payload);
            console.log("Chat notification sent to:", userId);
            return null;
        } catch (error) {
            console.error("sendNotificationOnMessage ERROR:", error);
            return null;
        }
    });

// ─────────────────────────────────────────────────────────────────────────────
// 2. NEW: Send notification to ALL admins when employee applies for leave
//    Trigger: New document created in "leaveRequests" collection
// ─────────────────────────────────────────────────────────────────────────────
exports.sendNotificationOnLeaveApply = functions.firestore
    .document("leaveRequests/{leaveId}")
    .onCreate(async (snapshot, context) => {
        try {
            const leave = snapshot.data();

            const employeeName = leave.employeeName || "An employee";
            const leaveType    = leave.leaveType    || "leave";
            const fromDate     = leave.fromDate     || "";
            const toDate       = leave.toDate       || "";
            const subject      = leave.subject      || "Leave Request";

            const notifTitle = "New Leave Request";
            const notifBody  = employeeName + " applied for " + leaveType +
                               " from " + fromDate + " to " + toDate +
                               ". Subject: " + subject;

            console.log("Leave applied by:", employeeName, "| Fetching admin list...");

            // Step 1: Get all admin UIDs from "admins" collection
            const adminsSnap = await admin.firestore()
                .collection("admins")
                .get();

            if (adminsSnap.empty) {
                console.log("No admins found in admins collection.");
                return null;
            }

            const adminUids = adminsSnap.docs.map(function(doc) { return doc.id; });
            console.log("Found " + adminUids.length + " admin(s):", adminUids);

            // Step 2: Fetch FCM tokens for all admins
            const tokenPromises = adminUids.map(function(uid) {
                return admin.firestore().collection("users").doc(uid).get();
            });
            const adminUserDocs = await Promise.all(tokenPromises);

            const validTokens = [];
            adminUserDocs.forEach(function(doc, i) {
                if (!doc.exists) {
                    console.warn("Admin user doc not found for uid: " + adminUids[i]);
                    return;
                }
                const token = doc.data().fcmToken;
                if (token && token.trim() !== "") {
                    validTokens.push(token);
                    console.log("Token found for admin " + adminUids[i]);
                } else {
                    console.warn("FCM token missing for admin: " + adminUids[i]);
                }
            });

            if (validTokens.length === 0) {
                console.log("No valid FCM tokens found. Notification skipped.");
                return null;
            }

            console.log("Sending notification to " + validTokens.length + " admin device(s)...");

            // Step 3: Send FCM multicast to all admin devices
            const message = {
                tokens: validTokens,
                notification: {
                    title: notifTitle,
                    body: notifBody,
                },
                data: {
                    type: "LEAVE_REQUEST",
                    leaveId: context.params.leaveId,
                    employeeName: employeeName,
                    leaveType: leaveType,
                    fromDate: fromDate,
                    toDate: toDate,
                    subject: subject,
                },
                android: {
                    priority: "high",
                    notification: {
                        sound: "default",
                        clickAction: "OPEN_LEAVE_REQUESTS",
                    },
                },
            };

            const response = await admin.messaging().sendEachForMulticast(message);
            console.log("Leave notification result: " + response.successCount + " success, " + response.failureCount + " failure(s).");

            response.responses.forEach(function(resp, idx) {
                if (!resp.success) {
                    console.error("Failed to send to token index " + idx + ":", resp.error.message);
                }
            });

            return null;
        } catch (error) {
            console.error("sendNotificationOnLeaveApply ERROR:", error);
            return null;
        }
    });

// ─────────────────────────────────────────────────────────────────────────────
// 3. NEW: Notify employee when admin updates leave status (Approved / Rejected)
//    Trigger: status field updated in existing leaveRequests document
// ─────────────────────────────────────────────────────────────────────────────
exports.sendNotificationOnLeaveStatusUpdate = functions.firestore
    .document("leaveRequests/{leaveId}")
    .onUpdate(async (change, context) => {
        try {
            const before = change.before.data();
            const after  = change.after.data();

            // Only proceed if status has actually changed
            if (before.status === after.status) {
                return null;
            }

            const newStatus       = after.status;
            const employeeUid     = after.uid;
            const leaveType       = after.leaveType       || "leave";
            const rejectionReason = after.rejectionReason || "";

            if (!employeeUid) {
                console.log("No employee UID found in leave document.");
                return null;
            }

            let notifTitle = "";
            let notifBody  = "";

            if (newStatus === "Approved") {
                notifTitle = "Leave Approved";
                notifBody  = "Your " + leaveType + " request has been approved.";
            } else if (newStatus === "Rejected") {
                notifTitle = "Leave Rejected";
                notifBody  = rejectionReason
                    ? "Your " + leaveType + " request was rejected. Reason: " + rejectionReason
                    : "Your " + leaveType + " request has been rejected.";
            } else {
                return null;
            }

            console.log("Leave status changed to " + newStatus + " for employee: " + employeeUid);

            // Fetch employee FCM token
            const userDoc = await admin.firestore()
                .collection("users")
                .doc(employeeUid)
                .get();

            if (!userDoc.exists) {
                console.log("Employee user doc not found:", employeeUid);
                return null;
            }

            const token = userDoc.data().fcmToken;
            if (!token || token.trim() === "") {
                console.log("Employee FCM token missing for:", employeeUid);
                return null;
            }

            // Send notification to employee device
            const message = {
                token: token,
                notification: {
                    title: notifTitle,
                    body: notifBody,
                },
                data: {
                    type: "LEAVE_STATUS_UPDATE",
                    leaveId: context.params.leaveId,
                    status: newStatus,
                    reason: rejectionReason,
                },
                android: {
                    priority: "high",
                    notification: {
                        sound: "default",
                        clickAction: "OPEN_MY_LEAVES",
                    },
                },
            };

            await admin.messaging().send(message);
            console.log("Leave status notification sent to employee: " + employeeUid);

            console.error("sendNotificationOnLeaveStatusUpdate ERROR:", error);
            return null;
        }
    });

// ─────────────────────────────────────────────────────────────────────────────
// 4. COST SAVER: Archive leads older than 7 days from RTDB → Firestore
//    Runs every day at midnight IST (18:30 UTC)
//
//  Why this saves money:
//  - RTDB charges per GB downloaded on EVERY admin open
//  - Firestore charges per READ only when data is accessed
//  - Old called leads are rarely needed → Firestore is 10x cheaper for them
//
//  What gets archived:
//  - Leads where calledAt > 0 AND calledAt < 7 days ago  (already called once)
//  - Pending leads (calledAt = 0) are KEPT in RTDB so employees can call them
// ─────────────────────────────────────────────────────────────────────────────
exports.archiveOldLeads = functions.pubsub
    .schedule("30 18 * * 0")   // 18:30 UTC Sunday = 00:00 IST Monday (weekly)
    .timeZone("Asia/Kolkata")
    .onRun(async (context) => {
        const db        = admin.database();
        const firestore = admin.firestore();
        const ONE_WEEK  = 7 * 24 * 60 * 60 * 1000;
        const cutoff    = Date.now() - ONE_WEEK;

        console.log("archiveOldLeads: starting. Cutoff =", new Date(cutoff).toISOString());

        // 1. Read all RTDB leads
        const snapshot = await db.ref("rtdb_leads").once("value");
        if (!snapshot.exists()) {
            console.log("archiveOldLeads: rtdb_leads is empty. Nothing to do.");
            return null;
        }

        const toArchive   = [];
        const rtdbDeletes = {};

        snapshot.forEach(function(userNode) {
            const uid = userNode.key;
            userNode.forEach(function(leadNode) {
                const leadId   = leadNode.key;
                const lead     = leadNode.val();
                const calledAt = (lead && lead.calledAt) ? Number(lead.calledAt) : 0;

                // Archive only leads that were called AND are older than 7 days
                // Never archive pending leads (calledAt=0) — employee still needs them
                if (calledAt > 0 && calledAt < cutoff) {
                    toArchive.push({ uid, leadId, lead: Object.assign({}, lead, { userId: uid }) });
                    rtdbDeletes["rtdb_leads/" + uid + "/" + leadId] = null;
                }
            });
        });

        if (toArchive.length === 0) {
            console.log("archiveOldLeads: no leads older than 7 days. Done.");
            return null;
        }

        console.log("archiveOldLeads: archiving " + toArchive.length + " leads...");

        // 2. Write to Firestore archived_leads in batches of 400
        const archivedAt = Date.now();
        const BATCH_SIZE = 400;

        for (let i = 0; i < toArchive.length; i += BATCH_SIZE) {
            const chunk = toArchive.slice(i, i + BATCH_SIZE);
            const batch = firestore.batch();
            chunk.forEach(function(item) {
                const ref = firestore.collection("archived_leads").doc(item.leadId);
                batch.set(ref, Object.assign({}, item.lead, { archivedAt: archivedAt }));
            });
            await batch.commit();
            console.log("archiveOldLeads: batch " + Math.ceil((i + 1) / BATCH_SIZE) + " committed.");
        }

        // 3. Delete archived leads from RTDB atomically
        if (Object.keys(rtdbDeletes).length > 0) {
            await db.ref().update(rtdbDeletes);
            console.log("archiveOldLeads: removed " + Object.keys(rtdbDeletes).length + " leads from RTDB.");
        }

        // 4. Recalculate rtdb_counters for all affected users
        const affectedUids = [...new Set(toArchive.map(function(x) { return x.uid; }))];
        const counterUpdates = {};

        for (const uid of affectedUids) {
            const remainingSnap = await db.ref("rtdb_leads").child(uid).once("value");
            let total = 0, connected = 0, interested = 0, pending = 0;

            if (remainingSnap.exists()) {
                remainingSnap.forEach(function(leadNode) {
                    const m      = leadNode.val();
                    const status = (m && m.status) ? m.status : "";
                    const called = (m && m.calledAt) ? Number(m.calledAt) : 0;
                    const isCalled = called > 0 || (status && status !== "Pending");
                    total++;
                    if (isCalled) {
                        if (status === "Interested" || status === "Connected") connected++;
                        if (status === "Interested") interested++;
                    } else {
                        pending++;
                    }
                });
            }

            counterUpdates["rtdb_counters/" + uid + "/total"]      = total;
            counterUpdates["rtdb_counters/" + uid + "/connected"]  = connected;
            counterUpdates["rtdb_counters/" + uid + "/interested"] = interested;
            counterUpdates["rtdb_counters/" + uid + "/pending"]    = pending;
        }

        if (Object.keys(counterUpdates).length > 0) {
            await db.ref().update(counterUpdates);
            console.log("archiveOldLeads: counters refreshed for " + affectedUids.length + " employees.");
        }

        console.log("archiveOldLeads: DONE. Archived=" + toArchive.length + " | Employees=" + affectedUids.length);

        // ── Step 5: Delete leads older than 30 days from Firestore archived_leads ──
        // After 30 days data is truly stale — no one needs it. Delete to keep storage free.
        try {
            const THIRTY_DAYS = 30 * 24 * 60 * 60 * 1000;
            const firestoreCutoff = Date.now() - THIRTY_DAYS;

            console.log("archiveOldLeads: cleaning Firestore leads older than 30 days...");

            const oldSnap = await firestore
                .collection("archived_leads")
                .where("archivedAt", "<", firestoreCutoff)
                .limit(400)
                .get();

            if (!oldSnap.empty) {
                // Delete in batches of 400
                let totalDeleted = 0;
                let snap = oldSnap;

                while (!snap.empty) {
                    const batch = firestore.batch();
                    snap.docs.forEach(function(doc) { batch.delete(doc.ref); });
                    await batch.commit();
                    totalDeleted += snap.size;
                    console.log("archiveOldLeads: deleted " + totalDeleted + " old Firestore leads so far...");

                    // Get next batch
                    if (snap.size < 400) break;
                    snap = await firestore
                        .collection("archived_leads")
                        .where("archivedAt", "<", firestoreCutoff)
                        .limit(400)
                        .get();
                }

                console.log("archiveOldLeads: Firestore cleanup DONE. Deleted " + totalDeleted + " leads older than 30 days.");
            } else {
                console.log("archiveOldLeads: no Firestore leads older than 30 days. Nothing to delete.");
            }
        } catch (e) {
            console.error("archiveOldLeads: Firestore cleanup error:", e.message);
        }

        return null;
    });
