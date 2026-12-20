// Site-wide constants for the public pages (privacy policy, footer, privacy notice).
//
// PRIVACY_CONTACT_EMAIL is the ONE place the privacy / grievance address is set: the policy page, the footer and
// anything else that shows it import it from here, so changing the address is a one-line edit + redeploy.
export const PRIVACY_CONTACT_EMAIL = "privacy@blockevidence.me";

// Shown as "Last updated" at the top of /privacy. Change BOTH when the policy text changes: the ISO value feeds
// the <time dateTime> attribute (machine-readable), the other is what people read.
export const PRIVACY_POLICY_LAST_UPDATED_ISO = "2026-12-20";
export const PRIVACY_POLICY_LAST_UPDATED = "20 December 2026";

// localStorage key that remembers the privacy notice was dismissed. The policy page names this key, so if it is
// renamed, update the "Cookies and local storage" section of src/app/privacy/page.tsx too.
export const PRIVACY_NOTICE_STORAGE_KEY = "be.privacyNoticeDismissed";
