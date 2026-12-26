import fs from "node:fs";
import path from "node:path";
import test, { after, before, beforeEach } from "node:test";
import {
  assertFails,
  assertSucceeds,
  initializeTestEnvironment,
} from "@firebase/rules-unit-testing";
import { deleteDoc, doc, getDoc, setDoc, updateDoc } from "firebase/firestore";

const PROJECT_ID = "rykersoft-abe84";
const USER_ID = "rules-test-user";
const OTHER_USER_ID = "other-rules-test-user";
const CODE_HASH = "a".repeat(64);
const INFORMANT = "com.rykersoft.informant";
const SUPERTHINKING = "com.rykersoft.superthinking";
const ADMIN_EMAIL = "heavensounds@gmail.com";
const HYPERSCRIBE_MOBILE = "com.rykersoft.hyperscribemobile";
const HYPERSCRIBE_DESKTOP = "com.rykersoft.hyperscribedesktop";
const GOOGLE = { firebase: { sign_in_provider: "google.com" } };

let testEnvironment;

before(async () => {
  testEnvironment = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules: fs.readFileSync(path.resolve("../firestore.rules"), "utf8"),
    },
  });
});

beforeEach(async () => {
  await testEnvironment.clearFirestore();
  await testEnvironment.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();
    await setDoc(doc(db, "unlockCodes", CODE_HASH), { packages: [INFORMANT] });
    await setDoc(doc(db, "providerKeys", INFORMANT), { gemini: "test-only-key" });
    await setDoc(doc(db, "providerKeys", SUPERTHINKING), { gemini: "other-test-key" });
    await setDoc(doc(db, "appCapabilities", INFORMANT), {
      packageName: INFORMANT,
      displayName: "INFORMANT",
      proEnabled: true,
      providerModel: "trusted-family",
      credentialFields: [
        { field: "gemini", label: "Gemini API key", provider: "gemini", required: false },
        { field: "openai", label: "OpenAI API key", provider: "openai", required: false },
      ],
    });
  });
});

test("only the verified administrator can manage catalog, keys, and grants", async () => {
  const adminDb = testEnvironment.authenticatedContext("admin", {
    email: ADMIN_EMAIL,
    email_verified: true,
    ...GOOGLE,
  }).firestore();
  const spoofedDb = testEnvironment.authenticatedContext("spoofed", {
    email: ADMIN_EMAIL,
    email_verified: false,
    ...GOOGLE,
  }).firestore();
  const passwordAdminDb = testEnvironment.authenticatedContext("password-admin", {
    email: ADMIN_EMAIL,
    email_verified: true,
    firebase: { sign_in_provider: "password" },
  }).firestore();
  await testEnvironment.withSecurityRulesDisabled(async (context) => {
    await setDoc(doc(context.firestore(), "users", USER_ID), { email: "user@example.com" });
  });
  await assertSucceeds(setDoc(doc(adminDb, "users", USER_ID, "entitlements", "apps"), {
    [INFORMANT]: true,
  }, { merge: true }));
  await assertSucceeds(setDoc(doc(adminDb, "providerKeys", INFORMANT), {
    gemini: "replacement-key",
    openai: "replacement-openai-key",
  }, { merge: true }));
  await assertFails(setDoc(doc(spoofedDb, "providerKeys", INFORMANT), {
    gemini: "spoofed-key",
  }, { merge: true }));
  await assertFails(setDoc(doc(passwordAdminDb, "providerKeys", INFORMANT), {
    gemini: "password-session-key",
  }, { merge: true }));
});

test("the hub's Hyperscribe capability seed, including providerKeysPackage, is accepted", async () => {
  const adminDb = testEnvironment.authenticatedContext("admin", {
    email: ADMIN_EMAIL,
    email_verified: true,
    ...GOOGLE,
  }).firestore();
  const credentialFields = ["gemini", "openai", "groq", "elevenlabs"].map((field) => ({
    field, label: field, provider: field, required: false,
  }));
  for (const packageId of [HYPERSCRIBE_MOBILE, HYPERSCRIBE_DESKTOP]) {
    // Mirrors EntitlementRepository.ensureHyperscribeCapabilityManifests (create, then merge-update).
    const seed = {
      packageName: packageId,
      displayName: packageId,
      proEnabled: true,
      providerModel: "trusted-family",
      providerKeysPackage: HYPERSCRIBE_MOBILE,
      credentialFields,
    };
    await assertSucceeds(setDoc(doc(adminDb, "appCapabilities", packageId), seed, { merge: true }));
    await assertSucceeds(setDoc(doc(adminDb, "appCapabilities", packageId), {
      ...seed, displayName: `${packageId} renamed`,
    }, { merge: true }));
  }
  await assertFails(setDoc(doc(adminDb, "appCapabilities", HYPERSCRIBE_DESKTOP), {
    providerKeysPackage: 42,
  }, { merge: true }));
  await assertFails(setDoc(doc(adminDb, "appCapabilities", HYPERSCRIBE_DESKTOP), {
    unexpectedField: true,
  }, { merge: true }));
});

after(async () => {
  await testEnvironment.cleanup();
});

test("unlock-code documents are never client-readable", async () => {
  const db = testEnvironment.authenticatedContext(USER_ID).firestore();
  await assertFails(getDoc(doc(db, "unlockCodes", CODE_HASH)));
});

test("owners cannot create their own entitlements", async () => {
  const db = testEnvironment.authenticatedContext(USER_ID).firestore();
  await assertFails(
    setDoc(doc(db, "users", USER_ID, "entitlements", "apps"), { [INFORMANT]: true }),
  );
});

test("clients cannot use the retired unlock-request path", async () => {
  const db = testEnvironment.authenticatedContext(USER_ID).firestore();
  await assertFails(setDoc(doc(db, "users", USER_ID, "unlockRequests", "attempt"), {
    codeHash: CODE_HASH,
    packageName: INFORMANT,
  }));
});

test("entitlements and provider keys stay user- and package-scoped", async () => {
  const ownerDb = testEnvironment.authenticatedContext(USER_ID, GOOGLE).firestore();
  const passwordOwnerDb = testEnvironment.authenticatedContext(USER_ID, {
    firebase: { sign_in_provider: "password" },
  }).firestore();
  const otherDb = testEnvironment.authenticatedContext(OTHER_USER_ID, GOOGLE).firestore();
  const anonymousDb = testEnvironment.unauthenticatedContext().firestore();
  await testEnvironment.withSecurityRulesDisabled(async (context) => {
    await setDoc(doc(context.firestore(), "users", USER_ID, "entitlements", "apps"), {
      [INFORMANT]: true,
    });
  });

  await assertSucceeds(getDoc(doc(ownerDb, "users", USER_ID, "entitlements", "apps")));
  await assertFails(getDoc(doc(otherDb, "users", USER_ID, "entitlements", "apps")));
  await assertFails(getDoc(doc(anonymousDb, "users", USER_ID, "entitlements", "apps")));
  await assertFails(setDoc(doc(ownerDb, "users", USER_ID, "entitlements", "apps"), {
    [SUPERTHINKING]: true,
  }, { merge: true }));
  await assertFails(updateDoc(doc(ownerDb, "users", USER_ID, "entitlements", "apps"), {
    [SUPERTHINKING]: true,
  }));
  await assertFails(deleteDoc(doc(ownerDb, "users", USER_ID, "entitlements", "apps")));
  await assertSucceeds(getDoc(doc(ownerDb, "providerKeys", INFORMANT)));
  await assertFails(getDoc(doc(ownerDb, "providerKeys", SUPERTHINKING)));
  await assertFails(getDoc(doc(anonymousDb, "providerKeys", INFORMANT)));
  // A legacy password session can still read its grant, but not provider keys.
  await assertSucceeds(getDoc(doc(passwordOwnerDb, "users", USER_ID, "entitlements", "apps")));
  await assertFails(getDoc(doc(passwordOwnerDb, "providerKeys", INFORMANT)));
});

test("informantShares supports Google-authenticated collaboration and blocks anonymous/password access", async () => {
  const ownerDb = testEnvironment.authenticatedContext(USER_ID, GOOGLE).firestore();
  const collaboratorDb = testEnvironment.authenticatedContext(OTHER_USER_ID, GOOGLE).firestore();
  const passwordDb = testEnvironment.authenticatedContext(USER_ID, {
    firebase: { sign_in_provider: "password" },
  }).firestore();
  const anonymousDb = testEnvironment.unauthenticatedContext().firestore();

  const shareId = "AbCdEfGh23456789XyZ123";
  const sharePayload = {
    id: shareId,
    kind: "item",
    title: "Shared Research Item",
    ownerUid: USER_ID,
    memberUids: [USER_ID],
    videos: [],
    videoSettings: {},
  };

  // Anonymous and password sessions cannot create or read shared sessions
  await assertFails(setDoc(doc(anonymousDb, "informantShares", shareId), sharePayload));
  await assertFails(setDoc(doc(passwordDb, "informantShares", shareId), sharePayload));

  // Google user can create their own share session and artifacts
  await assertSucceeds(setDoc(doc(ownerDb, "informantShares", shareId), sharePayload));
  await assertSucceeds(
    setDoc(doc(ownerDb, "informantShares", shareId, "artifacts", "notes_v1"), {
      key: "notes_v1",
      kind: "notes",
      videoId: "v1",
      payload: { content: "Initial notes" },
      updatedAt: 1,
      updatedByUid: USER_ID,
      updatedByName: "Owner",
    }),
  );

  // Another Google user with the link can read, update, and add/edit artifacts
  await assertSucceeds(getDoc(doc(collaboratorDb, "informantShares", shareId)));
  await assertSucceeds(
    setDoc(
      doc(collaboratorDb, "informantShares", shareId),
      { memberUids: [USER_ID, OTHER_USER_ID], title: "Updated Title" },
      { merge: true },
    ),
  );
  await assertSucceeds(
    setDoc(
      doc(collaboratorDb, "informantShares", shareId, "artifacts", "analyses_v1"),
      {
        key: "analyses_v1",
        kind: "analyses",
        videoId: "v1",
        payload: { result_podcast: "{}" },
        updatedAt: 2,
        updatedByUid: OTHER_USER_ID,
        updatedByName: "Collaborator",
      },
      { merge: true },
    ),
  );

  // Collaborator cannot hijack ownerUid or delete someone else's session
  await assertFails(
    setDoc(
      doc(collaboratorDb, "informantShares", shareId),
      { ownerUid: OTHER_USER_ID },
      { merge: true },
    ),
  );
  await assertFails(deleteDoc(doc(collaboratorDb, "informantShares", shareId)));

  // Owner can delete their own session
  await assertSucceeds(deleteDoc(doc(ownerDb, "informantShares", shareId)));
});

test("personal INFORMANT cloud sync is strictly owner-scoped and requires Google sign-in", async () => {
  const ownerDb = testEnvironment.authenticatedContext(USER_ID, GOOGLE).firestore();
  const otherDb = testEnvironment.authenticatedContext(OTHER_USER_ID, GOOGLE).firestore();
  const passwordDb = testEnvironment.authenticatedContext(USER_ID, {
    firebase: { sign_in_provider: "password" },
  }).firestore();
  const anonymousDb = testEnvironment.unauthenticatedContext().firestore();

  const paths = [
    ["users", USER_ID, "informantSync", "profile"],
    ["users", USER_ID, "informantItems", "item-1"],
    ["users", USER_ID, "informantItems", "item-1", "artifacts", "notes_item-1"],
    ["users", USER_ID, "informantProjects", "proj-1"],
    ["users", USER_ID, "informantProjects", "proj-1", "artifacts", "project_chat"],
    ["users", USER_ID, "informantWire", "feed-1"],
  ];

  for (const segments of paths) {
    // Owner with Google session can write, read, and delete
    await assertSucceeds(setDoc(doc(ownerDb, ...segments), { updatedAt: 1, ok: true }));
    await assertSucceeds(getDoc(doc(ownerDb, ...segments)));

    // Other users, legacy password sessions, and anonymous sessions are blocked
    await assertFails(getDoc(doc(otherDb, ...segments)));
    await assertFails(setDoc(doc(otherDb, ...segments), { updatedAt: 2 }));
    await assertFails(deleteDoc(doc(otherDb, ...segments)));
    await assertFails(getDoc(doc(passwordDb, ...segments)));
    await assertFails(setDoc(doc(passwordDb, ...segments), { updatedAt: 2 }));
    await assertFails(getDoc(doc(anonymousDb, ...segments)));
    await assertFails(setDoc(doc(anonymousDb, ...segments), { updatedAt: 2 }));

    // Owner can clean up their own doc
    await assertSucceeds(deleteDoc(doc(ownerDb, ...segments)));
  }
});

test("calendar real-time push collections are strictly owner-scoped and require Google sign-in", async () => {
  const ownerDb = testEnvironment.authenticatedContext(USER_ID, GOOGLE).firestore();
  const otherDb = testEnvironment.authenticatedContext(OTHER_USER_ID, GOOGLE).firestore();
  const passwordDb = testEnvironment.authenticatedContext(USER_ID, {
    firebase: { sign_in_provider: "password" },
  }).firestore();
  const anonymousDb = testEnvironment.unauthenticatedContext().firestore();

  const paths = [
    ["users", USER_ID, "calendarWatchChannels", "idx-chan-1"],
    ["users", USER_ID, "calendarSyncSignals", "sig-1"],
    ["users", USER_ID, "calendarPushDevices", "android-dev-1"],
  ];

  for (const segments of paths) {
    await assertSucceeds(setDoc(doc(ownerDb, ...segments), { updatedAt: "2026-12-11T00:00:00Z", rev: 1 }));
    await assertSucceeds(getDoc(doc(ownerDb, ...segments)));

    await assertFails(getDoc(doc(otherDb, ...segments)));
    await assertFails(setDoc(doc(otherDb, ...segments), { rev: 2 }));
    await assertFails(deleteDoc(doc(otherDb, ...segments)));
    await assertFails(getDoc(doc(passwordDb, ...segments)));
    await assertFails(setDoc(doc(passwordDb, ...segments), { rev: 2 }));
    await assertFails(getDoc(doc(anonymousDb, ...segments)));
    await assertFails(setDoc(doc(anonymousDb, ...segments), { rev: 2 }));

    await assertSucceeds(deleteDoc(doc(ownerDb, ...segments)));
  }
});

test("INFORMANT links enforce tab scope, revisions, ownership and permanent revocation", async () => {
  const { collection, getDocs, writeBatch } = await import("firebase/firestore");
  const owner = testEnvironment.authenticatedContext(USER_ID, GOOGLE).firestore();
  const guest = testEnvironment.authenticatedContext(OTHER_USER_ID, GOOGLE).firestore();
  const anon = testEnvironment.unauthenticatedContext().firestore();
  const password = testEnvironment.authenticatedContext("password").firestore();
  const path = "informantRooms/r2_" + "a".repeat(32);
  const tab = path + "/tabs/a";
  const room = { owner: USER_ID, mode: "together", active: true, title: "Test" };
  const data = { label: "Notes", body: "test", access: "view", revision: 1 };
  await assertFails(setDoc(doc(guest, path), room));
  const batch = writeBatch(owner);
  batch.set(doc(owner, path), room);
  batch.set(doc(owner, tab), data);
  await assertSucceeds(batch.commit());
  await assertFails(getDoc(doc(anon, tab)));
  await assertFails(getDoc(doc(password, path)));
  await assertFails(getDocs(collection(guest, "informantRooms")));
  await assertSucceeds(getDocs(collection(guest, path + "/tabs")));
  await assertFails(setDoc(doc(guest, tab + "2"), data));
  await assertFails(updateDoc(doc(guest, tab), { body: "mine", revision: 2 }));
  await assertFails(updateDoc(doc(guest, tab), { access: "edit", revision: 2 }));
  await assertSucceeds(updateDoc(doc(owner, tab), { access: "edit", revision: 2 }));
  await assertSucceeds(updateDoc(doc(guest, tab), { body: "shared", revision: 3 }));
  await assertFails(updateDoc(doc(guest, tab), { body: "stale", revision: 3 }));
  await assertFails(updateDoc(doc(guest, tab), { access: "view", revision: 4 }));
  await assertFails(deleteDoc(doc(guest, tab)));
  await assertFails(updateDoc(doc(guest, path), { owner: OTHER_USER_ID }));
  await assertSucceeds(updateDoc(doc(owner, path), { active: false }));
  await assertFails(getDoc(doc(guest, tab)));
  await assertFails(updateDoc(doc(guest, tab), { body: "late", revision: 4 }));
  await assertFails(setDoc(doc(owner, path), room));
  const follow = path.replace("r2_a", "r2_b");
  await assertSucceeds(setDoc(doc(owner, follow), { ...room, mode: "follow" }));
  await assertFails(setDoc(doc(owner, follow + "/tabs/a"), { ...data, access: "edit" }));
  await assertSucceeds(setDoc(doc(owner, follow + "/tabs/a"), data));
  await assertSucceeds(deleteDoc(doc(owner, follow + "/tabs/a")));
});

test("INFORMANT public research has author control and one private ballot per account", async () => {
  const { writeBatch, increment } = await import("firebase/firestore");
  const owner = testEnvironment.authenticatedContext(USER_ID, GOOGLE).firestore();
  const guest = testEnvironment.authenticatedContext(OTHER_USER_ID, GOOGLE).firestore();
  const base = "informantResearch/a-b_c012345/";
  const post = base + "posts/test";
  const poll = base + "polls/test";
  const data = { owner: USER_ID, label: "Summary", body: "test" };
  await assertFails(setDoc(doc(guest, post), data));
  await assertSucceeds(setDoc(doc(owner, post), data));
  await assertSucceeds(getDoc(doc(guest, post)));
  await assertFails(getDoc(doc(testEnvironment.unauthenticatedContext().firestore(), post)));
  await assertFails(deleteDoc(doc(guest, post)));
  await assertSucceeds(deleteDoc(doc(owner, post)));
  const zero = { "0": 0, "1": 0, "2": 0, "3": 0 };
  const payload = { owner: USER_ID, question: "True?", options: ["Yes","No"], counts: zero };
  await assertFails(setDoc(doc(owner, poll), { ...payload, counts: { ...zero, "0": 5 } }));
  await assertSucceeds(setDoc(doc(owner, poll), payload));
  const ballot = poll + "/votes/" + OTHER_USER_ID;
  const vote = (choice, amount = 1) => {
    const batch = writeBatch(guest);
    batch.set(doc(guest, ballot), { choice });
    batch.update(doc(guest, poll), { ["counts." + choice]: increment(amount) });
    return batch.commit();
  };
  await assertFails(setDoc(doc(guest, ballot), { choice: "0" }));
  await assertFails(updateDoc(doc(guest, poll), { "counts.0": 1 }));
  await assertFails(vote("2"));
  await assertFails(vote("0", 2));
  await assertSucceeds(vote("1"));
  await assertFails(vote("0"));
  await assertFails(getDoc(doc(owner, ballot)));
  await assertSucceeds(getDoc(doc(guest, ballot)));
  await assertFails(deleteDoc(doc(guest, ballot)));
});
