const { onRequest } = require("firebase-functions/v2/https");
const { getAuth } = require("firebase-admin/auth");
const { getFirestore } = require("firebase-admin/firestore");

// Temporary function to change email - DELETE AFTER USE
exports.changeEmailOnce = onRequest(async (req, res) => {
    try {
        const oldEmail = req.query.old;
        const newEmail = req.query.new;
        const secret   = req.query.secret;

        // Basic protection
        if (secret !== "adyapan2025") {
            return res.status(403).json({ error: "Forbidden" });
        }

        if (!oldEmail || !newEmail) {
            return res.status(400).json({ error: "old and new query params required" });
        }

        // Find user by old email
        const user = await getAuth().getUserByEmail(oldEmail);
        console.log("User found:", user.uid);

        // Update Firebase Auth email
        await getAuth().updateUser(user.uid, { email: newEmail });
        console.log("Auth email updated");

        // Update Firestore users collection
        const db = getFirestore();
        await db.collection("users").doc(user.uid).update({ email: newEmail });
        console.log("Firestore updated");

        return res.json({
            success: true,
            uid: user.uid,
            oldEmail,
            newEmail,
            message: "Email changed successfully!"
        });
    } catch (err) {
        console.error("Error:", err.message);
        return res.status(500).json({ error: err.message });
    }
});
