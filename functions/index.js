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

            return null;
        } catch (error) {
            console.error("sendNotificationOnLeaveStatusUpdate ERROR:", error);
            return null;
        }
    });
