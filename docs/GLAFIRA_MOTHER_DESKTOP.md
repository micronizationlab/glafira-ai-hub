# GLAFIRA Mother Desktop — product and engineering specification

**Date:** 2026-12-04  
**Status:** owner-provided architecture direction; documentation only  
**Implementation status:** not implemented or verified by this document

## 1. Purpose and product boundary

GLAFIRA Mother Desktop is the Windows-first desktop administration and operations client for the owner-operated GLAFIRA-Mother control plane. It provides the owner's desktop interface to Mother services; it is not the Mother server itself and does not become an independent authority for identity, policy, provider routing, permissions, token issuance or ledger state.

Keep these products distinct:

- **GLAFIRA-Mother (server/control plane):** authoritative network services and APIs described in `GLAFIRA_NETWORK_BUSINESS_AND_TOKEN_ECONOMY.md`.
- **GLAFIRA Mother Desktop:** owner's desktop administration client for the Mother control plane, including operational views and owner-authorized administration.
- **GLAFIRA Desktop:** the separate user-facing desktop companion described in `GLAFIRA_DESKTOP.md`; it is not the Mother administration client.
- **GLAFIRA Agent:** a subordinate execution worker, not a second Mother or a replacement for the desktop client.
- **GLAFIRA Core:** policy and task authority according to the Core and Bridge specifications. A desktop UI must not bypass Core/Mother authorization boundaries.

The desktop client may connect to the owner's remote Mother server and to explicitly configured local AI services on the same workstation. These are separate connection targets and trust boundaries.

## 2. Selected desktop foundation

The selected direction for Mother Desktop is:

- Tauri 2 as the desktop shell and Rust host boundary;
- React 19 and TypeScript for the UI;
- Vite for development and production bundling;
- Tailwind CSS 4 and shadcn/ui for the component and styling foundation;
- Zustand for ephemeral client/UI state;
- TanStack Query for remote and local service data fetching, cache, invalidation and synchronization.

Use a maintained Tauri 2 + React + TypeScript + Tailwind starter as the initial scaffold rather than recreating standard frontend infrastructure. A candidate starter must be reviewed for maintenance activity, dependency versions, license, security posture, Windows build support and unnecessary features before adoption. Do not treat a template as an approved runtime dependency until that review is recorded.

Zustand must not become a second source of truth for server-owned state. TanStack Query caches data returned by Mother/FastAPI/Ollama; authoritative changes remain on the service that owns the data. UI-only transient state (open panels, selected tab, temporary filters) belongs in Zustand or component state.

## 3. Architecture and service boundaries

### 3.1 Desktop layers

1. **React presentation:** administration screens, dashboards, settings, connection status, operational logs and owner confirmation flows.
2. **Frontend application state:** Zustand for transient UI state; TanStack Query for request lifecycle and cache.
3. **Tauri command boundary:** narrowly scoped Rust commands for OS integration, secure local configuration access, process lifecycle and approved local-service operations.
4. **Service adapters:** typed clients for Mother APIs, the existing FastAPI service and Ollama's local HTTP API.
5. **Operating-system integration:** Windows credential protection, installer/update lifecycle, notifications and controlled process management.

Do not put secrets, authorization decisions or unrestricted process execution in the React layer. Tauri commands must validate inputs and enforce explicit allowlists. Avoid broad shell, filesystem or arbitrary URL capabilities.

### 3.2 Mother connection

Mother Desktop connects to the authoritative Mother control-plane endpoints over authenticated TLS. It must show the selected server identity/environment, connection health, authenticated owner identity, permission scope and last successful synchronization. Administrative operations must be authorized by Mother and recorded in its audit trail; hiding a UI control is not authorization.

The client must fail closed when server identity, authentication, authorization or operation outcome is uncertain. Retrying a write requires an idempotency key or an explicit status reconciliation. Do not infer success from a timeout.

### 3.3 Local AI connection

The preferred first integration is to reuse the existing FastAPI + Ollama stack, rather than embedding another model runtime or building a second orchestration backend.

- Connect to the configured FastAPI endpoint using its existing authenticated contract.
- Connect to a local Ollama instance through its OpenAI-compatible API where direct local inference is explicitly enabled.
- Treat remote Mother/FastAPI and local Ollama as different endpoints with independent health, credentials, trust and policy.
- Keep model/provider selection and task authorization under the existing Core/provider-routing policy. The UI may request a model or display configuration, but must not bypass policy or silently substitute providers.
- Local model availability does not imply permission to use private project data. Apply project isolation and data-sharing rules before sending prompts or files.
- Default local Ollama access to loopback only. Do not expose an unauthenticated Ollama endpoint to LAN/WAN. If remote access is deliberately enabled later, require an authenticated, encrypted and owner-approved gateway.
- Surface offline state, selected model, endpoint and actionable connection errors. Never report an inference as completed until the backend confirms its result.

Ollama's OpenAI compatibility is the minimal-integration path. A direct llama.cpp/llama-server adapter may be evaluated later behind the same provider-neutral interface; it is not a prerequisite for the first Mother Desktop milestone.

### 3.4 Reference projects, not embedded dependencies

- **Jan (Apache-2.0):** reference implementation for an offline-first desktop AI client, local server and MCP integration. It may inform UX and API integration. Embedding Jan's core or redistributing its components requires a separate dependency and license review.
- **NativeLab (AGPL-3.0):** reference only for llama.cpp process lifecycle and model acquisition ideas. Do not copy, link, embed or redistribute its code without an explicit AGPL compatibility and distribution review.
- Neither project is required at runtime in Mother Desktop.

## 4. Secure updater and release distribution

A production-distributed Mother Desktop build must have a secure update path. The selected direction is the official Tauri 2 updater plugin (`tauri-plugin-updater`) with GitHub Releases as the initial release channel.

Expected release flow:

1. Generate an updater signing key pair using the Tauri CLI signer command supported by the pinned Tauri version.
2. Store the private signing key only in protected GitHub Actions Secrets (for example, `TAURI_SIGNING_PRIVATE_KEY` and its required password secret, if configured). Never commit it, include it in build artifacts or place it in the installed client.
3. Put only the corresponding public verification key in the Tauri updater configuration (`tauri.conf.json`).
4. Enable updater artifact generation (for example, `createUpdaterArtifacts: true`) in the release build configuration.
5. Build release artifacts in CI, generate the required detached signatures, and publish the artifacts and updater manifest (commonly `latest.json`) through GitHub Releases using a pinned and reviewed `tauri-apps/tauri-action` workflow.
6. Configure the client to check the intended release endpoint, verify the signature before installation, and present update state clearly to the owner.
7. Test clean install, update from the previous supported version, invalid signature rejection, interrupted download/install recovery and rollback/recovery behavior before enabling automatic production rollout.

The exact configuration keys, CLI flags, action inputs and manifest behavior must be checked against the pinned Tauri/plugin/action versions during implementation; examples in this document are architectural guidance, not a tested workflow.

**Key-loss warning:** loss or compromise of the updater private key is a release-security incident. Preserve an encrypted offline recovery copy under owner control, restrict CI secret access, rotate credentials through a documented incident procedure, and test the recovery process. Never place the private key in source control or a public artifact.

GitHub Releases is the initial distribution choice, not a permanent requirement. Any later alternative distribution channel must preserve signature verification and a trustworthy update origin.

## 5. Windows security and permissions

- Use Windows-protected credential storage (DPAPI-backed or an appropriately reviewed OS credential store) for device-bound tokens and secrets. Do not store secrets in plaintext frontend storage, logs, crash reports or synchronized project memory.
- Use least-privilege Tauri capabilities and narrowly scoped commands. Review the Tauri permission/capability manifest as part of each feature.
- Restrict local AI connections to explicitly configured endpoints; validate schemes, hosts and ports and prevent arbitrary URL or SSRF-style access through privileged commands.
- Do not enable unrestricted shell execution, arbitrary filesystem access, silent startup persistence, microphone capture or screen capture.
- Any process start/stop feature must use a fixed executable allowlist, validated arguments, bounded output capture and explicit owner-visible controls.
- Destructive, financial, publishing, credential, account, token-ledger and network-policy operations must follow the existing Mother/Core approval and audit requirements.
- Do not log access tokens, signing material, prompts containing private data or full sensitive request/response bodies.

## 6. UI and operational behavior

Mother Desktop should provide an owner-oriented administration interface rather than duplicating the consumer chat client. Initial screen groups may include:

- Mother server connection and environment identity;
- service health and operational status;
- account/device administration and revocation;
- task/network overview and bounded worker status;
- model/provider configuration visibility and local Ollama health;
- token ledger and billing views with read-only-by-default presentation;
- approvals and audit history;
- release/update status and diagnostics.

These are target UI areas, not claims that corresponding backend APIs or production operations already exist. Each screen must be backed by an accepted service contract. Unsupported operations must be clearly marked unavailable rather than simulated.


## 6.1 Single tray flower and two interface modes

Mother Desktop has one persistent Windows notification-area (system tray) entry. Its tray icon is the GLAFIRA five-petal flower mark. The application can remain minimized to this icon without keeping a full window open.

### Tray icon and connection status

- The flower is the persistent entry point to the application; do not create separate tray icons for Desktop and Server.
- The flower changes color according to the actual connection state:
  - **Green:** the configured Mother/server connection is online and has passed its health check.
  - **Gray:** offline, disconnected or not currently verified as online.
  - **Red:** an explicit connection or service error has been detected.
- Do not show green merely because the local desktop process is running. The color reflects verified service connectivity, not application process state.
- If Mother and a separately configured local AI backend have different health states, the tray's primary color reflects Mother connectivity; the opened switcher or interface must show the local AI status separately.
- Provide an accessible tooltip/status description so color is not the only means of communicating state.

### Two-position interface switcher

Clicking the flower opens a compact switcher with exactly two destinations:

1. **Desktop** — opens the regular Windows user-facing GLAFIRA Desktop interface.
2. **Server** — opens the GLAFIRA server/Mother administration interface.

Selecting a destination opens or activates that interface. It must not start a second independent Mother authority or duplicate background services. The two destinations are views/interfaces over their respective existing application/service boundaries.

The switcher is a launcher/navigation surface, not a third full application mode. The selected interface may open in the main application window; the flower remains available in the system tray so the owner can switch between Desktop and Server again.

### Lifecycle and behavior

- Closing or minimizing the active interface window returns the application to the tray; it does not silently stop Mother services or background connectivity monitoring.
- An explicit **Exit** command is separate from closing/minimizing and terminates the desktop client cleanly. Any active local process it owns must be stopped or safely handed off according to the process lifecycle contract.
- If the Mother server is offline, the flower shows gray (or red for a detected error); the switcher remains available so the owner can still open the Desktop interface and inspect the Server interface's offline/diagnostic state.
- Switching between Desktop and Server must preserve each interface's session/navigation state where practical and must not duplicate messages, commands, background jobs or service processes.
- The two destinations must retain their own authorization and data boundaries. Showing the Server interface does not grant administrative rights by itself; Mother still authenticates and authorizes every administrative operation.
- Startup-at-login remains opt-in and reversible. The tray icon must not imply hidden microphone capture, screen capture or unrestricted background activity.

### Acceptance criteria for the tray experience

- A single GLAFIRA flower icon is visible in the Windows notification area while the client is running in tray mode.
- Green/gray/red status reflects verified online/offline/error state and is also available as accessible text.
- Clicking the flower presents exactly two destinations: Desktop and Server.
- Desktop opens the regular Windows GLAFIRA Desktop interface; Server opens the GLAFIRA server/Mother administration interface.
- Closing either interface returns to the tray without terminating the client; explicit Exit terminates it.
- Switching destinations does not create duplicate service processes or bypass authorization.

## 7. Delivery sequence

1. **Specification and contract alignment:** reconcile Mother Desktop with Mother server, Core, Bridge, identity, audit and existing GLAFIRA Desktop boundaries.
2. **Scaffold:** pin Tauri 2, React 19, TypeScript, Vite, Tailwind 4, shadcn/ui, Zustand and TanStack Query versions; establish lint, formatting, type-check and Rust checks.
3. **Read-only connectivity:** implement authenticated Mother health/status and local Ollama/FastAPI health checks with explicit endpoint identity.
4. **Owner UI foundation:** navigation, environment indicator, connection state, accessible layout and diagnostics.
5. **Authorized operations:** add one service contract at a time, with permission checks, confirmation, idempotency and audit evidence.
6. **Release pipeline:** signed Windows artifacts, updater manifest, key custody and signature-failure tests.
7. **Acceptance:** clean Windows installation, upgrade, signature rejection, offline behavior, revoked-session behavior, local backend unavailable/restart, credential protection and audit verification.

No phase is complete merely because its design is documented.

## 8. Acceptance criteria

- Mother Desktop is clearly separated from the Mother server, GLAFIRA Desktop and GLAFIRA Agent.
- The application uses the pinned Tauri 2 / React / TypeScript frontend stack and passes reproducible CI checks.
- Mother API requests use authenticated TLS and server-side authorization; sensitive actions are audited.
- Local Ollama access is explicitly configured and does not expose an unauthenticated service beyond loopback by default.
- FastAPI and Ollama connection failures are distinguishable from Mother server failures.
- Provider routing, project isolation and owner approval cannot be bypassed through the desktop UI.
- Secrets are protected by the OS and never appear in frontend storage or logs.
- Release artifacts are signed; invalid or missing signatures are rejected.
- An installed supported version can update from a trusted release, and interrupted/failed updates have a documented recovery path.
- Unsupported or unimplemented service operations are not represented as working features.

## 9. Explicit non-goals

- Replacing GLAFIRA-Mother server services with a desktop process.
- Replacing the separate user-facing GLAFIRA Desktop client.
- Turning Mother Desktop into a second Core or an independent policy authority.
- Embedding Jan or NativeLab as mandatory runtime dependencies.
- Bundling or downloading large language models as part of the initial desktop installer.
- Exposing Ollama directly to the public internet.
- Implementing new token, wallet, VPN, identity or scheduler services solely in the desktop UI.

---

This document records an intended architecture and selected technology direction. It does not establish that the desktop client, updater, local AI bridge, APIs, CI workflow or any listed UI capability has been implemented or accepted.
