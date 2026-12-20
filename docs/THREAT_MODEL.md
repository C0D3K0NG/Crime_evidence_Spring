# Threat model

Written 2026-12-20 for security review 2 (items 1 and 2). It describes the system as deployed: one AWS EC2 VM running
Caddy, the Spring backend, Postgres, an offline IPFS node and a single-host Fabric test network (one org's peers, the
orderer and the CA). The frontend runs on Vercel. It is honest about what the design does and does not protect, and
it ends with what a production design would change. Constraint references: C-08 (backend custodies Fabric user keys),
C-10 (one master key protects every content key).

## 1. Assets and where they live

| Asset | Where | Protected by |
|---|---|---|
| Evidence content (files, metadata documents) | IPFS (`--offline`, C-09), as AES-256-GCM ciphertext | A per-item content key (F2) |
| Content keys | Postgres `evidence_content_keys`, RSA-wrapped per authorised user | Each user's RSA private key |
| Users' RSA private keys | Postgres `user_keys`, AES-encrypted | `BLOCKEVIDENCE_ENCRYPTION_MASTER_KEY` (C-10) |
| Master key, JWT signing secret, DB password, seed password, wallet passphrase | `/opt/blockevidence/.env` (root:root 0600). Passed to the container as environment variables, so also visible to `docker inspect` | File permissions on the VM |
| Fabric user identities (cert + private key per user) | Wallet directory on the VM, mounted read-only into the backend | File permissions; a passphrase only if the keys are PKCS#8-encrypted (A2-Q5) |
| Custody record: hashes, CIDs, custodian, history | Fabric ledger: peers and orderer on the same VM | Hash chain plus endorsement, all inside one org on one host |
| Read model, cases, users, audit log, notifications | Postgres | DB password; the network is internal to the Docker host |

## 2. Review item 1: server-held keys. Who can do what if a component is compromised

### 2.1 The API process (e.g. remote code execution in the Spring app)
- **Can:**
  - Read the master key from memory or the environment.
  - Decrypt every user's private key, then unwrap every content key and read every evidence item, past and future (C-10).
  - Mint a valid JWT for any user (it holds the signing secret).
  - Read every wallet key and sign Fabric transactions as any enrolled user (C-08), so it can do anything any role can do on the ledger.
  - Read and alter Postgres, including deleting `audit_log` rows.
- **Cannot:**
  - Make the chaincode accept a write its role rules refuse. The rules are checked against the signing certificate.
  - Change a recorded hash, CID or earlier version on the ledger, which is append-only through the chaincode.
  - Swap stored content without detection. Verify, the report and the C5 integrity sweep re-hash the ciphertext against the ledger.
  - Hide a projection edit for long. The sweep rewrites the projection from the ledger within one interval.
- **Net effect:** confidentiality is lost entirely. Integrity of what is already recorded holds. New writes can be forged in any user's name, but each one is a visible, attributed ledger transaction.

### 2.2 The VM (root on the host)
- **Can:** everything in 2.1, plus:
  - Read `.env` and the wallet from disk.
  - Read every container's memory.
  - Stop, start or replace the Fabric peers, the orderer and the CA, because all nodes of the single org run on this host.
  - With the orderer's and peers' own keys, in principle build an alternative chain from some point onward.
- **Cannot:** forge a chain that matches a copy taken earlier. The ledger's tamper-evidence against root therefore rests on an independent copy existing (the off-host backup, R12 in TEST_CHECKLIST). With one org on one host, nothing else holds one.
- **Net effect:** root on the VM is total compromise. The design accepts this (C-08 and C-10, "NOT CLOSED").

### 2.3 Postgres alone (leaked DB password or exposed port, no code execution)
- **Can read:**
  - Names, emails and bcrypt password hashes.
  - Cases and team lists.
  - The audit log, with IP addresses.
  - Ciphertext key material: encrypted user keys and wrapped content keys. This is useless without the master key, which is not in the database.
- **Can write:**
  - Edit the read model. Detail views read the ledger directly, and the sweep repairs the list views.
  - Delete or alter `audit_log` rows. Nothing makes them tamper-evident.
  - Insert a user row with a role and a known bcrypt hash, then log in through the API. As a PROSECUTOR that account can add itself to a case, and the app then re-wraps the content keys for it. So **DB write access becomes content access through the app**, without the master key ever leaving the server.
  - Insert case-member rows directly. Since A5 this widens what the user can see (ledger fields), but not content: a member row without a wrapped key still gets NO_KEY.
- **Cannot:**
  - Write to the ledger as that new account. It has no Fabric identity; enrolment is an offline registrar step (A2).
  - Change any recorded hash.

### 2.4 What the server-held design accepts, in one sentence
The backend is trusted with every secret, so a compromised backend or host can read everything and act as anyone. The
ledger still makes every action attributable and every change to recorded content detectable.

## 3. Review item 2: one organisation, one host, one trust domain

(My reading of review item 2: every role is an identity in one Fabric org, issued by one CA and run on one machine, so the
blockchain's "no single party can rewrite history" property holds only against outsiders, not against whoever operates
that machine.)

- **Endorsement:** endorsement policies are only as independent as the organisations that endorse. With one org,
  "endorsed" means "signed by our own peer".
- **Separation of duties:** the police, the lab, the prosecution and the court are roles in one CA, not separate
  organisations. An operator who can issue certificates can issue any role.
- **Ledger copies:** every copy of the ledger is on the same disk, so there is no second copy to compare against except the backups.

## 4. What a production design would be

1. **Separate organisations on separate machines.** One Fabric org each for police, forensic lab, prosecution and
   court, each with its own CA, peers and operators. The endorsement policy requires signatures from more than one org
   for custody-changing transactions, so no single operator can rewrite or forge history alone. Each org keeps a full
   copy of the ledger, which removes the "one disk" weakness in 2.2.
2. **Client-side signing.** The user's Fabric private key lives on their device: a smart card, a platform
   authenticator, or a browser-held key unlocked by WebAuthn. Fabric Gateway's offline-signing flow lets the backend
   prepare a proposal and the client sign it, so the backend never holds user signing keys. That removes C-08's
   residual: a compromised backend can no longer sign as anyone.
3. **Client-side decryption.** The same applies to the RSA key that unwraps content keys. The server stores and serves
   ciphertext and wrapped keys but cannot read content. That removes C-10. A server compromise then yields ciphertext only.
4. **HSM or KMS for organisation keys.** CA signing keys and peer/orderer identities sit in an HSM through PKCS#11
   (Fabric's BCCSP), so even root on a node cannot copy them, only use them while it holds the machine.
5. **Tamper-evident audit log.** Ship audit records off-host to append-only storage (for example S3 Object Lock in
   compliance mode), or anchor a hash of each batch on the ledger, so deleting rows in Postgres is detectable.
6. **Identity proofing and revocation.** Accounts are issued through a joiner/leaver process with a channel CRL
   (A2's residual), so a revoked officer's certificate stops endorsing.

## 5. Proposal (awaiting owner approval, NOT implemented): server secrets in AWS Secrets Manager

**Scope.** Move `BLOCKEVIDENCE_ENCRYPTION_MASTER_KEY` and `FABRIC_WALLET_PASSPHRASE` (optionally also the JWT secret and
DB password) out of `/opt/blockevidence/.env`. The backend fetches them at startup using the EC2 instance role. This
does not redesign identity; it is a partial step.

**Design.**
- **The secret:** one JSON secret, `blockevidence/prod/backend`, encrypted with the account's default `aws/secretsmanager` KMS key.
- **Fetching it:** at startup an `EnvironmentPostProcessor` reads it with the AWS SDK's default credentials chain (instance role through IMDSv2) and adds the values as property sources.
  - They are never written to disk or to the container's environment, so `docker inspect` no longer shows them.
  - A missing secret or missing permission fails startup, as a missing master key does today (C-07).
- **Locally:** nothing changes. Without the `aws-secrets` profile the app keeps reading environment variables.
- **IMDS hop limit:** a container is one network hop further from IMDS than the host. IMDSv2 must allow a response hop limit of 2, or only the host can fetch the credentials. Raising it lets every container on the bridge network fetch the role's credentials. To keep the secret to the backend, also block 169.254.169.254 for every other container, for example with an iptables rule in `deploy/vm-setup.sh`.

**Dependency (needs your approval, C-04).**
- **Recommended:** `software.amazon.awssdk:secretsmanager`, imported through the `software.amazon.awssdk:bom` with the version pinned at implementation time. It brings the AWS SDK core, the HTTP client and the credentials chain: about 10 jars and a few MB.
- **Alternative:** `io.awspring.cloud:spring-cloud-aws-starter-secrets-manager` (`spring.config.import=aws-secretsmanager:...`). It is less code, but it must have a release that supports Spring Boot 4.x, which I would check before choosing it.
- **KMS-only variant:** keep an encrypted master-key blob in `.env` and call `kms:Decrypt` at startup. It needs `software.amazon.awssdk:kms` instead.

**IAM policy.** An inline policy on the instance role that SSM already uses:
```json
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Sid": "ReadBackendSecret",
      "Effect": "Allow",
      "Action": "secretsmanager:GetSecretValue",
      "Resource": "arn:aws:secretsmanager:<region>:<account-id>:secret:blockevidence/prod/backend-??????"
    }
  ]
}
```
The `-??????` suffix matches the random suffix Secrets Manager appends. Nothing else is granted: no List, no Put, no
Rotate. With a customer-managed KMS key instead of the default, also allow `kms:Decrypt` on that key ARN, with a
`kms:ViaService = secretsmanager.<region>.amazonaws.com` condition.

**Cost.**
- **Secrets Manager:** USD 0.40 per secret per month, plus USD 0.05 per 10,000 API calls. One secret read once per startup is about USD 0.40 a month.
- **KMS-only variant:** USD 1 per customer-managed key per month plus USD 0.03 per 10,000 requests. With the AWS-managed key it is free.
- These are list prices as I know them; please check the pricing page for your region before deciding.

**What it stops.**
- Secrets leaking from the disk: a copied `.env`, a VM snapshot or AMI shared by mistake, a backup tarball, or a file left in a home directory.
- Secrets showing up in `docker inspect` or in a crash dump of the environment.
- Undetected access to the secrets. Every `GetSecretValue` is logged in CloudTrail, and detaching the policy revokes access immediately, without touching the VM.
- Hard rotation. Rotating becomes "update the secret, restart the backend". Rotating the master key still needs a re-encryption of `user_keys`, which is not built.

**What it does not stop.**
- Root on the VM, which can call IMDS and fetch the secret itself.
- A compromised API process, which holds the master key in memory after startup. 2.1 is unchanged.
- C-08: the wallet key files stay on disk. The passphrase helps only if those keys are PKCS#8-encrypted, so I would encrypt them first.
- A Postgres-only compromise (2.3), which never needed the master key.
- Insider abuse by anyone with IAM rights over the secret.

**In short:** it moves secrets from "any file read on the VM" to "running code on the VM", and adds an audit trail. It
does not change who the backend trusts. Only section 4, items 2 and 3, does that.
