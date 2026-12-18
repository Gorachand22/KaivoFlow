# KaivoFlow BrowserMCP — Master Memory & Continuity Brain (`docs/memory.md`)

> **Next Agent / ChatGPT ke liye Instructions:**
> 1. Pehle ye poori file dhyan se padho — isme hamara abhi tak ka goal, exact architecture, current code state, bugs/gaps, aur next steps verified hain.
> 2. **Pro-Developer Standard:** Production-grade, clean, fast, memory-safe aur optimized code likho; KaivoFlow ke dark + `royalGold` GlassCard UI style ko match karo; bina Gradle build + real-device verification ke kisi cheez ko "done" mat bolo.
> 3. **Auto-Memory Rule:** Har major milestone, bug fix, ya architectural change ke baad **isi `docs/memory.md` ko automatically update karo** (kya complete hua, kya pending hai, naye files/endpoints) taaki continuity kabhi na toote.

---

## 1. Hamara Main Goal Kya Hai?

Ham **KaivoFlow Android Browser** (`d:\android_app\KaivoFlow`) ke andar ek **production-grade, OAuth 2.1–enabled BrowserMCP** bana rahe hain — bilkul hamare Windows/Chrome **AI MCP Bridge** (`D:\Original Extension\ai_mcp_bridge\src`) ke security & UX level ka.

Isse ChatGPT, Claude, Grok jaise remote AI clients **FRP Tunnel** ke through hamare phone ke KaivoFlow browser tabs/groups ko safely control kar sakenge:
- **Public Connector URL:** `https://<your-domain>/browser-mcp/mcp`
- **Phone Local Listener:** `http://127.0.0.1:5680/mcp` (loopback-only, FRP ke through exposed)
- **Installed App on Phone:** `com.kaivoflow.app.debug` (ADB device: `7d922506` / `RMX3461`)

### Hard Boundaries (Kabhi Mat Todna)
1. **Windows AI MCP Bridge ko BILKUL MAT CHHEDNA:**
   - `https://<your-domain>/mcp` -> Windows `frpc.toml` (`localPort = 37190`) -> `D:\Original Extension\ai_mcp_bridge`
   - Oracle FRPS (port `7000`) aur Windows extension untouched rahenge.
2. **Namespace Isolation:** Android BrowserMCP ke saare MCP + OAuth + `.well-known` endpoints **`/browser-mcp/`** prefix ke andar hi chalenge taaki root `/mcp` se koi collision na ho.
3. **Zero Unverified Claims:** Bina `./gradlew` compile/test aur real phone (`7d922506`) par test kiye production-ready mat bolna.

---

## 2. System Architecture & Diagrams

### A. Network & FRP Tunnel Topology
```mermaid
flowchart LR
    AI["ChatGPT / Claude / MCP Client"] -->|"HTTPS (Public)"| FRPS["Oracle FRPS (port 7000)<br/><your-domain>"]
    FRPS -->|"Root /* & /mcp (DO NOT TOUCH)"| WinFRPC["Windows frpc.toml<br/>localPort = 37190"]
    WinFRPC --> WinBridge["Windows AI MCP Bridge"]
    FRPS -->|"locations = ['/browser-mcp']"| AndFRPC["Android BrowserFrpService<br/>(FRPC binary)"]
    AndFRPC -->|"127.0.0.1:5680"| Server["BrowserMcpServer.kt"]
    Server --> Proto["BrowserMcpProtocol.kt"]
    Proto --> Ctrl["BrowserMcpController.kt"]
    Ctrl --> Tabs["Enabled Tab Group WebViews"]
```

### B. KaivoFlow Browser App Entrypoints (Jo Phone Par Installed Hai)
```mermaid
flowchart TD
    Menu["3-Dots Menu (MenuSheet.kt)"] -->|"Top Gold Card"| Council["AI Council (CouncilScreen.kt)<br/>Multi-AI workspaces"]
    Menu --> Plugins["Plugins Sheet (PluginsSheet.kt)"]
    Plugins --> FrpCard["FrpTunnelSettingsCard<br/>Server, Port 7000, Token, Domain<br/>Save & Test + Remote Toggle + Logs"]
    Plugins --> McpCard["BrowserMcpSecurityCard<br/>Universal Token (Create/Rotate/Revoke)<br/>Local + Public URL + Enabled Group Count"]
    Tabs["Tabs Sheet (TabsSheet.kt)"] -->|"Group 3-Dots Menu"| GroupToggle["Enable / Disable Browser MCP<br/>(Non-incognito groups only, no per-group token)"]
```

### C. Target OAuth 2.1 + Universal Master Token Flow (Modeled on `ai_mcp_bridge`)
```mermaid
sequenceDiagram
    participant C as ChatGPT / MCP Client
    participant S as BrowserMcpServer (/browser-mcp/*)
    participant O as Phone Owner (Consent HTML)

    C->>S: POST /browser-mcp/mcp (no token)
    S-->>C: 401 + WWW-Authenticate: Bearer resource_metadata=".../browser-mcp/.well-known/oauth-protected-resource"
    C->>S: GET /browser-mcp/.well-known/oauth-protected-resource
    C->>S: GET /browser-mcp/.well-known/oauth-authorization-server
    C->>S: POST /browser-mcp/oauth/register (Dynamic Client Registration)
    S-->>C: 201 client_id (+ client_secret if confidential)
    C->>S: GET /browser-mcp/oauth/authorize (PKCE S256)
    S-->>O: HTML Consent Page (enter Universal Master Token)
    O->>S: POST /browser-mcp/oauth/authorize (Master Token)
    S-->>C: 302 redirect_uri?code=...&state=...
    C->>S: POST /browser-mcp/oauth/token (code + code_verifier)
    S-->>C: access_token (24h) + refresh_token (30d)
    Note over S: Universal Token rotate karne par SAARE OAuth clients revoke honge!
```

---

## 3. Abhi Tak Kya-Kya Ban Chuka Hai (Verified Code State)

**Git Branch:** `antigravity-phase-1` (Base HEAD: `ac97154`).  
**Latest Verified Build & Install:** `:feature:browser:testDebugUnitTest` + `:app:assemblePlayDebug` **PASSED** (`BUILD SUCCESSFUL`), aur `app-play-debug.apk` phone (`7d922506` / `RMX3461`) par `adb install -r` se **Success** ke saath install aur launch ho chuka hai.

1. **Universal Token + Permission Modes (`BrowserMcpAccessStore.kt`):**
   - Device-wide 256-bit (64-char hex) Universal Token, SHA-256 hashed (`browser_mcp_access`).
   - `BrowserMcpPermissionMode` (`ASK` / Standard, `STRICT`, `READ_ONLY`) persisted aur `BrowserMcpProtocol.kt` mein server-side enforced.
   - `rotateToken()` / `revokeToken()` automatically `BrowserMcpOAuthStore.revokeAll()` call karke saare OAuth clients disconnect kar dete hain.
2. **OAuth 2.1 + PKCE `S256` Server (`BrowserMcpOAuthStore.kt`, `BrowserMcpOAuthHandler.kt`, `BrowserMcpRateLimiter.kt`):**
   - `EncryptedSharedPreferences` (`AES256_GCM`) backed OAuth store: Dynamic Client Registration (`bmcp_client_...`, `bmcp_secret_...`), SHA-256 hashed `bmcp_at_...` (24h) & `bmcp_rt_...` (30d, single-use rotation), max 200 clients.
   - Saare routes `/browser-mcp/` namespace ke andar mounted:
     - `/browser-mcp/.well-known/oauth-protected-resource`
     - `/browser-mcp/.well-known/oauth-authorization-server` & `/browser-mcp/.well-known/openid-configuration`
     - `/browser-mcp/oauth/register`, `/browser-mcp/oauth/authorize` (KaivoFlow-themed HTML consent page), `/browser-mcp/oauth/token`, `/browser-mcp/oauth/revoke`
   - `BrowserMcpServer.kt` (`127.0.0.1:5680`) dono auth accept karta hai (Universal Master Token + OAuth Access Token), `401` par `WWW-Authenticate: Bearer resource_metadata=".../browser-mcp/.well-known/oauth-protected-resource"` bhejta hai, aur proxy-aware `FailureRateLimiter` (`X-Forwarded-For` right-to-left) use karta hai (valid credentials kabhi lock nahi hote).
3. **Group-Scoped MCP Protocol (`BrowserMcpProtocol.kt` & `BrowserMcpController.kt`):**
   - **6 Tools:** `groups`, `browser`, `inspect`, `interact`, `debug`, `configure`.
   - `READ_ONLY` mutating operations block karta hai; `STRICT` `debug` `evaluate` & `cookies` block karta hai.
4. **FRP Tunnel & UI (`BrowserFrpService.kt`, `FrpConfigStore.kt`, `PluginsSheet.kt`, `PluginsViewModel.kt`):**
   - `PluginsSheet.kt` -> `BrowserMcpSecurityCard` mein ab **Permission Mode** selector (`Standard`, `Strict`, `Read-only`) aur **Connected OAuth Clients** list (client name, redirect host, active tokens, individual **Revoke** button) live dikhte hain.
5. **Unit Tests (`BrowserMcpOAuthTest.kt`):**
   - Full OAuth 2.1 PKCE `S256` flow, refresh-token rotation replay protection, client revocation, aur `FailureRateLimiter` unit tests pass.

### Security Reminder
- Purana ChatGPT share mein paste kiya gaya group token exposed ho chuka hai — **kabhi reuse mat karna**.

---

## 4. Verified Live Status (100% E2E Complete)
- **ChatGPT OAuth 2.1 E2E Verified:** `kavio_broswer` plugin ChatGPT mein `/browser-mcp/oauth/authorize` (`bmcp_client_...`) ke through successfully connect ho gaya (`"Primary is now connected"`), aur phone par **Connected OAuth clients** card mein **`1` (`ChatGPT`, `Revoke`)** live dikh raha hai — bina `AI_MCP_Tunnel` (`/mcp`) ko disturb kiye!
- **Phase 1–2 Complete & Verified:**
  - `BrowserFrpService.kt`, `PluginsViewModel.kt`, `PluginsSheet.kt`: `Save & test` freeze fixed, ANSI-free color-coded `Activity log`, `Copy`/`Copied` endpoint boxes, segmented `PERMISSION MODE`, aligned `Rotate token` + `Revoke` buttons.
  - `BrowserMcpVisualizer.kt` + `BrowserMcpScripts.kt` + `BrowserMcpController.kt` + `BrowserMcpProtocol.kt`: Set-of-Marks (`image="marked"`), compact low-token tree, `find:` direct targets, `verified` form read-back, `wait`, `select_option`, `browser(batch)` parallel group control, `debug(request)` + resource timing.
  - Gradle `:feature:browser:testDebugUnitTest` + `:app:assemblePlayDebug` **PASSED**; `kaivoflow-browser-mcp` Antigravity mein live verified.
