/**
 * Email change script using Firebase Auth REST API
 * Uses firebase-tools' stored credentials (no service account needed)
 */
const { execSync } = require("child_process");
const https = require("https");

const PROJECT_ID = "leaddialer-4ac7e";
const OLD_EMAIL  = "rakshashinde2020@gmail.com";
const NEW_EMAIL  = "rakshashinde@adyapan.com";

// Get access token from firebase-tools (already logged in)
function getAccessToken() {
    try {
        const token = execSync(
            "npx firebase-tools@latest login:print-token 2>nul",
            { encoding: "utf-8", stdio: ["pipe", "pipe", "pipe"] }
        ).trim();
        return token;
    } catch (e) {
        // Try alternate method
        const result = execSync(
            "npx firebase-tools@latest --version 2>nul && npx firebase-tools@latest login:ci --no-localhost 2>nul || echo NOOP",
            { encoding: "utf-8" }
        );
        throw new Error("Could not get access token: " + e.message);
    }
}

async function httpRequest(options, body) {
    return new Promise((resolve, reject) => {
        const req = https.request(options, (res) => {
            let data = "";
            res.on("data", (chunk) => data += chunk);
            res.on("end", () => {
                try { resolve({ status: res.statusCode, body: JSON.parse(data) }); }
                catch(e) { resolve({ status: res.statusCode, body: data }); }
            });
        });
        req.on("error", reject);
        if (body) req.write(JSON.stringify(body));
        req.end();
    });
}

async function changeEmail() {
    const admin = require("firebase-admin");

    // Use firebase-tools' gcloud credentials from application default
    try {
        // Try with Application Default Credentials via gcloud
        const { GoogleAuth } = require("google-auth-library");
        const auth  = new GoogleAuth({ scopes: ["https://www.googleapis.com/auth/cloud-platform"] });
        const client = await auth.getClient();
        const tokenRes = await client.getAccessToken();
        const accessToken = tokenRes.token;

        console.log("✅ Got access token");

        // Use Identity Toolkit API to find user by email
        const lookupRes = await httpRequest({
            hostname: "identitytoolkit.googleapis.com",
            path: `/v1/projects/${PROJECT_ID}/accounts:lookup`,
            method: "POST",
            headers: {
                "Authorization": `Bearer ${accessToken}`,
                "Content-Type": "application/json"
            }
        }, { email: [OLD_EMAIL] });

        if (lookupRes.status !== 200 || !lookupRes.body.users) {
            throw new Error("User not found: " + JSON.stringify(lookupRes.body));
        }

        const user = lookupRes.body.users[0];
        const uid  = user.localId;
        console.log("✅ Found user:", uid, "|", user.email);

        // Update email using Identity Toolkit API
        const updateRes = await httpRequest({
            hostname: "identitytoolkit.googleapis.com",
            path: `/v1/projects/${PROJECT_ID}/accounts:update`,
            method: "POST",
            headers: {
                "Authorization": `Bearer ${accessToken}`,
                "Content-Type": "application/json"
            }
        }, { localId: uid, email: NEW_EMAIL });

        if (updateRes.status !== 200) {
            throw new Error("Auth update failed: " + JSON.stringify(updateRes.body));
        }

        console.log("✅ Firebase Auth email updated:", OLD_EMAIL, "→", NEW_EMAIL);

        // Now update Firestore
        admin.initializeApp({ projectId: PROJECT_ID });
        const db = admin.firestore();
        const usersSnap = await db.collection("users").where("email", "==", OLD_EMAIL).get();

        if (usersSnap.empty) {
            // Try by uid directly
            await db.collection("users").doc(uid).update({ email: NEW_EMAIL });
        } else {
            for (const doc of usersSnap.docs) {
                await doc.ref.update({ email: NEW_EMAIL });
            }
        }

        console.log("✅ Firestore email updated");
        console.log("🎉 DONE! Email changed:", OLD_EMAIL, "→", NEW_EMAIL);

    } catch (err) {
        console.error("❌ Error:", err.message);
    }
}

changeEmail().then(() => process.exit(0)).catch(() => process.exit(1));
