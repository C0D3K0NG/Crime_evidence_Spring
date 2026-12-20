import type { Metadata } from "next";
import Link from "next/link";
import SiteHeader from "@/components/site/SiteHeader";
import SiteFooter from "@/components/site/SiteFooter";
import {
  PRIVACY_CONTACT_EMAIL,
  PRIVACY_NOTICE_STORAGE_KEY,
  PRIVACY_POLICY_LAST_UPDATED,
  PRIVACY_POLICY_LAST_UPDATED_ISO,
} from "@/lib/site";

// Public route, no login: nothing here reads the session, and the dashboard's auth redirect lives only in
// app/dashboard/[userId]/layout.tsx, so /privacy is reachable by anyone.
//
// Every statement below describes what the code actually does (docs/features/privacy-policy.md maps each claim to
// the file it comes from). If the backend's handling of personal data changes - a new field, a new log, automatic
// deletion, a new third party - this text must change with it, together with PRIVACY_POLICY_LAST_UPDATED.

export const metadata: Metadata = {
  title: "Privacy Policy | BlockEvidence",
  description: "How BlockEvidence collects, uses, stores and protects personal data.",
};

const SECTIONS = [
  { id: "introduction", title: "Introduction" },
  { id: "information-we-collect", title: "Information we collect" },
  { id: "how-we-use-it", title: "How we use it" },
  { id: "storage-and-security", title: "How it's stored and secured" },
  { id: "blockchain-records", title: "Blockchain records" },
  { id: "cookies-and-storage", title: "Cookies and local storage" },
  { id: "data-retention", title: "Data retention" },
  { id: "sharing", title: "Sharing and third parties" },
  { id: "your-rights", title: "Your rights" },
  { id: "children", title: "Children" },
  { id: "changes", title: "Changes to this policy" },
  { id: "contact", title: "Contact" },
] as const;

const linkClass =
  "text-primary underline underline-offset-4 hover:brightness-110 rounded-sm focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring";

function Section({ id, title, children }: { id: string; title: string; children: React.ReactNode }) {
  return (
    <section id={id} aria-labelledby={`${id}-heading`} className="scroll-mt-24 space-y-4">
      <h2 id={`${id}-heading`} className="text-xl font-bold tracking-tight text-foreground sm:text-2xl">
        {title}
      </h2>
      {children}
    </section>
  );
}

function MailLink() {
  return (
    <a href={`mailto:${PRIVACY_CONTACT_EMAIL}`} className={linkClass}>
      {PRIVACY_CONTACT_EMAIL}
    </a>
  );
}

export default function PrivacyPolicyPage() {
  return (
    <div className="min-h-screen bg-background text-foreground selection:bg-primary/30">
      <SiteHeader />

      <main className="mx-auto max-w-3xl px-6 pb-20 pt-28 sm:pt-32">
        <header className="mb-10 space-y-3 border-b border-border pb-8">
          <h1 className="text-3xl font-black tracking-tight sm:text-4xl">Privacy Policy</h1>
          <p className="text-sm text-muted-foreground">
            Last updated: <time dateTime={PRIVACY_POLICY_LAST_UPDATED_ISO}>{PRIVACY_POLICY_LAST_UPDATED}</time>
          </p>
        </header>

        <nav aria-label="On this page" className="mb-12 rounded-lg border border-border bg-card p-5">
          <h2 className="mb-3 text-sm font-semibold uppercase tracking-wider text-muted-foreground">On this page</h2>
          <ol className="grid list-decimal gap-x-8 gap-y-1.5 pl-5 text-sm sm:grid-cols-2">
            {SECTIONS.map((s) => (
              <li key={s.id}>
                <a href={`#${s.id}`} className={linkClass}>
                  {s.title}
                </a>
              </li>
            ))}
          </ol>
        </nav>

        <div className="space-y-12 text-[15px] leading-7 text-foreground/85 [&_li]:pl-1 [&_strong]:text-foreground [&_ul]:list-disc [&_ul]:space-y-2 [&_ul]:pl-6">
          <Section id="introduction" title="Introduction">
            <p>
              BlockEvidence (&quot;we&quot;, &quot;us&quot;) provides a platform for recording and managing digital
              evidence and its chain of custody. This policy explains what personal data the BlockEvidence website
              (blockevidence.me) and its service (api.blockevidence.me) collect, why, how the data is stored and
              protected, and the rights you have over it.
            </p>
            <p>
              The platform is used by authorised personnel, such as evidence collectors, forensic analysts,
              prosecutors, judges, auditors and administrators. Accounts are created by an administrator; there is no
              public sign-up. Anyone can read the public pages of this website without an account.
            </p>
            <p>
              We have written this policy with India&apos;s Digital Personal Data Protection Act, 2023 in mind. Where
              that Act applies, we act as the data fiduciary for the account and activity data described below.
            </p>
          </Section>

          <Section id="information-we-collect" title="Information we collect">
            <p>
              <strong>Account information.</strong> For each user account: full name, email address, department
              (if provided), role, the date the account was created and whether it is active. Your password is never
              stored. Only a one-way bcrypt hash of it is kept.
            </p>
            <p>
              <strong>Sign-in sessions.</strong> When you sign in we issue a short-lived access token and a refresh
              token. The server keeps only a one-way (SHA-256) hash of each refresh token, linked to your account,
              with its expiry time.
            </p>
            <p>
              <strong>Audit log.</strong> To keep the evidence trail accountable, the service records security-relevant
              events: viewing or downloading an evidence item, a request that was refused for lack of permission, a
              failed authentication, use of a session after an account was deactivated, and too many requests in a
              short time (recorded once per minute per account or address, not for every refused request). Each entry holds the
              account ID and email address (when the user is known), the action, the item or address involved, the
              time, and the IP address the request came from.
            </p>
            <p>
              <strong>Evidence and case information.</strong> Users upload evidence files and enter details about them
              (type, description, location, notes, collection time) and about cases. We also record the file&apos;s
              original name, type, size and a cryptographic hash of its content, and which account collected it.
              Evidence files and case details can contain personal data about other people, such as the people
              involved in a case. They are entered by authorised users in the course of their duties, and the
              platform treats them as described in this policy.
            </p>
            <p>
              <strong>Custody and workflow records.</strong> Custody transfers, verification results, approvals,
              archiving and disposal requests, and the account and role that performed each one.
            </p>
            <p>
              <strong>Technical information.</strong> Like any website, our hosting providers receive standard request
              data such as your IP address, browser type and the page requested, in order to deliver the site. Our
              server keeps operational logs for troubleshooting.
            </p>
            <p>
              We do <strong>not</strong> use analytics, advertising, tracking pixels, fingerprinting or third-party
              scripts, and we do not buy personal data from anyone.
            </p>
          </Section>

          <Section id="how-we-use-it" title="How we use it">
            <ul>
              <li>to sign you in, keep you signed in, and decide what your role allows you to see and do;</li>
              <li>to store evidence, record its chain of custody and let authorised users verify that it has not been altered;</li>
              <li>to keep an audit trail of who accessed which evidence, when and from where, and to detect misuse;</li>
              <li>to notify users about activity that needs their attention, such as a pending custody transfer;</li>
              <li>to operate, secure and troubleshoot the service; and</li>
              <li>to meet legal obligations, including requests from courts and other lawful authorities.</li>
            </ul>
            <p>We do not use personal data for advertising or profiling, and we do not sell it.</p>
          </Section>

          <Section id="storage-and-security" title="How it's stored and secured">
            <ul>
              <li>
                <strong>Database.</strong> Account data, the audit log, case information, in-app notifications and the
                encrypted keys that protect evidence are stored in a PostgreSQL database on our servers.
              </li>
              <li>
                <strong>Evidence files.</strong> Each evidence file and its details are encrypted (AES-256-GCM) with a key
                unique to that item before they are stored. That key is itself encrypted separately for each user
                allowed to open the item. Encrypted files are kept on our own IPFS storage node, which is not connected
                to the public IPFS network.
              </li>
              <li>
                <strong>Ledger.</strong> A record of each evidence item and every custody event is written to a
                permissioned Hyperledger Fabric blockchain ledger run on our servers (see the next section).
              </li>
              <li>
                <strong>Location.</strong> These servers are hosted by Amazon Web Services in the Mumbai (ap-south-1)
                region, India.
              </li>
              <li>
                <strong>In transit.</strong> All traffic between your browser and our website or service is encrypted
                with HTTPS (TLS).
              </li>
              <li>
                <strong>Access control.</strong> Every request is authenticated and checked against the user&apos;s role
                and case membership. Database, storage and ledger services are not reachable from the internet. Only
                the HTTPS endpoint is.
              </li>
            </ul>
            <p>
              No system is perfectly secure. If we become aware of a personal data breach that affects you, we will
              notify you and the relevant authority as required by law.
            </p>
          </Section>

          <Section id="blockchain-records" title="Blockchain records">
            <p>
              <strong>
                Records written to the blockchain ledger are permanent. They cannot be edited or deleted, by us or by
                anyone else.
              </strong>{" "}
              That permanence is what makes the chain of custody trustworthy.
            </p>
            <p>
              To limit the personal data this affects, we keep names, email addresses and evidence content off the
              ledger. The ledger holds identifiers and integrity data: evidence and case identifiers, cryptographic
              hashes, storage references for the encrypted files, statuses, timestamps, and the internal account ID
              and role of the user who performed each action. Each user&apos;s ledger identity is a digital
              certificate that carries the same account ID and role.
            </p>
            <p>
              Because of this, a request to delete your data cannot remove ledger entries that reference your account
              ID. We can delete or de-identify the information that links that ID to you, such as your name and
              email, where the law allows and we are not required to keep it (see{" "}
              <a href="#your-rights" className={linkClass}>Your rights</a>).
            </p>
          </Section>

          <Section id="cookies-and-storage" title="Cookies and local storage">
            <p>
              This website <strong>does not set cookies</strong> and uses no advertising or analytics cookies or
              similar technologies. It stores only what is strictly necessary in your browser:
            </p>
            <ul>
              <li>
                <strong>Session storage (only while you are signed in):</strong> your access token, your refresh token,
                and basic profile details (account ID, name, email, department and role) used to display the dashboard.
                Session storage belongs to a single browser tab. It is cleared when you sign out or close that tab.
              </li>
              <li>
                <strong>Local storage:</strong> a single setting, <code className="rounded bg-muted px-1.5 py-0.5 text-[13px]">{PRIVACY_NOTICE_STORAGE_KEY}</code>,
                that remembers you closed the privacy notice so it is not shown again. It contains no personal data. You
                can remove it by clearing this site&apos;s data in your browser.
              </li>
            </ul>
            <p>Because nothing optional is stored, there is nothing to opt in to or out of.</p>
          </Section>

          <Section id="data-retention" title="Data retention">
            <p>The service is used to keep evidence for legal proceedings, so most records are kept long term. Today:</p>
            <ul>
              <li>
                <strong>Accounts</strong> are kept while they are in use. An account can be deactivated, which blocks
                sign-in. Account records are not deleted automatically.
              </li>
              <li>
                <strong>Audit log entries</strong>, including IP addresses, are not deleted automatically. They are
                kept as part of the evidence trail.
              </li>
              <li>
                <strong>Evidence records</strong> are never deleted by the system. Items can be archived or disposed of
                through an approval process, and that decision is itself recorded.
              </li>
              <li>
                <strong>Sign-in sessions:</strong> access tokens expire after 15 minutes and refresh tokens after 7
                days, or when you sign out. Their hashed server-side records are not reused after that.
              </li>
              <li>
                <strong>Server logs</strong> are kept in size-limited files that are automatically overwritten as new
                entries are written.
              </li>
              <li>
                <strong>Ledger entries</strong> are permanent (see <a href="#blockchain-records" className={linkClass}>Blockchain records</a>).
              </li>
            </ul>
            <p>
              We review retention periodically and will erase personal data that is no longer needed and that we are
              not required by law to keep. When we do, we will update this section.
            </p>
          </Section>

          <Section id="sharing" title="Sharing and third parties">
            <p>We do not sell or rent personal data. We share it only as follows:</p>
            <ul>
              <li>
                <strong>Within the platform:</strong> with other authorised users, according to their role and case
                membership. For example, a prosecutor or judge on a case can see the evidence and custody history of
                that case.
              </li>
              <li>
                <strong>Vercel</strong> hosts this website. It processes standard request data (such as IP addresses)
                to deliver pages, and may do so outside India.
              </li>
              <li>
                <strong>Amazon Web Services (AWS)</strong> provides the servers in Mumbai, India, that run our service,
                database, file storage and ledger.
              </li>
              <li>
                <strong>Cloudflare</strong> provides DNS for our domain names only. It answers lookups for those names
                and does not carry or see the traffic between you and our service.
              </li>
              <li>
                <strong>Legal requirements:</strong> where required by law or by an order of a court or other lawful
                authority.
              </li>
            </ul>
            <p>
              The site&apos;s fonts and images are served from our own website. No third-party scripts, trackers or
              embedded content are loaded.
            </p>
          </Section>

          <Section id="your-rights" title="Your rights">
            <p>Subject to the Digital Personal Data Protection Act, 2023 and other applicable law, you have the right to:</p>
            <ul>
              <li>
                <strong>Access:</strong> obtain a summary of the personal data we hold about you and how we process
                it, and the identities of those we have shared it with.
              </li>
              <li>
                <strong>Correction and updating:</strong> have inaccurate or incomplete data corrected or completed.
                Account details are maintained by administrators, so contact us or your administrator to change them.
              </li>
              <li>
                <strong>Erasure, where technically and legally possible:</strong> ask us to delete your personal data.
                We will do so unless we must keep it to meet a legal obligation or for pending legal proceedings.
                Ledger entries cannot be erased (see <a href="#blockchain-records" className={linkClass}>Blockchain records</a>).
              </li>
              <li>
                <strong>Withdraw consent</strong> where our processing relies on your consent. This does not affect
                processing already carried out, and the account may no longer be usable.
              </li>
              <li>
                <strong>Nominate</strong> another person to exercise these rights on your behalf in the event of
                death or incapacity.
              </li>
              <li>
                <strong>Grievance redressal:</strong> raise a complaint with us about how your data is handled. We will
                respond within the time required by law. If you are not satisfied with our response, you may complain
                to the Data Protection Board of India.
              </li>
            </ul>
            <p>
              To exercise any of these rights, email <MailLink />. We may need to verify your identity before
              acting on a request.
            </p>
          </Section>

          <Section id="children" title="Children">
            <p>
              The platform is intended only for authorised professionals. It is not directed at children (under 18),
              and we do not knowingly create accounts for them. Evidence relating to minors may be handled on the
              platform by authorised users as part of their official duties, under the same protections described
              above.
            </p>
          </Section>

          <Section id="changes" title="Changes to this policy">
            <p>
              We may update this policy when our practices or the law change. The &quot;Last updated&quot; date at the
              top shows when it last changed. If we make significant changes, we will make them clear on this website
              before they take effect.
            </p>
          </Section>

          <Section id="contact" title="Contact">
            <p>
              For questions about this policy, to exercise your rights, or to raise a grievance, contact our privacy
              and grievance contact at <MailLink />.
            </p>
            <p>
              <Link href="/" className={linkClass}>
                Back to the home page
              </Link>
            </p>
          </Section>
        </div>
      </main>

      <SiteFooter />
    </div>
  );
}
