# Campus E-Card Read-Only Technical Spec (v1)

- Status: Finalized (v1 read-only)
- Scope: `android/core-campus`, `android/app`
- Related decisions:
  - [ADR-0012 Multi-site session and cookie allowlist](../adr/0012-multi-site-session-and-cookie-allowlist.md)
  - [ADR-0014 Home duty board replaces carousel](../adr/0014-home-duty-board-replaces-carousel.md)
  - [ADR-0017 Pickup code identity display](../adr/0017-pickup-code-identity-display.md)

## 1. Scope and Non-Goals

### In Scope (v1)
- Read-only campus e-card balance from `function.do?...&menu=data`.
- Read-only transaction list from `POST https://ykth5.swun.edu.cn/bill/fun_bill.do` with `date=null` (today's bill).
- Native gateway session reuse via `NativeGatewayCampusSession` (`app.swun.edu.cn`) for `POST /interface_ddm/rest/http/ykt/getYktMenu.htm`.
- Offscreen `WebView` bridge for `ykth5.swun.edu.cn` Ruishu HTTP 412 resolution, `window.timestamp` extraction, `function.do` navigation, balance HTML extraction, and in-page `fun_bill.do` fetch.
- Compose UI integration (`EcardScreen` and `DockId.CARD` wiring) delivered in PR 2.

### Explicit Non-Goals (v1)
- No write or payment endpoints: no recharge, transfer, utility deduction, payment QR code, loss report, freeze, or password change.
- No `removeAllCookies()` (per ADR-0012); only clear `ykth5.swun.edu.cn` scoped cookies on account switch or logout.
- No business logic, parsing, or WebView orchestration inside `MainActivity.kt` or `AppRoot.kt`.
- No real name, student ID, card number, `acco_id`, `stu_code`, balance, or merchant name in logs, docs, or test fixtures.

## 2. Confirmed Protocol Flow

1. **Menu lookup** (`app.swun.edu.cn`):
   - `POST https://app.swun.edu.cn/interface_ddm/rest/http/ykt/getYktMenu.htm` via `NativeGatewayCampusSession` (existing `token` header and `appKey=GiITvn` MD5 signature envelope).
   - Returns `list[]` containing menu items (`id`, `name`, `seq`, `icon`, `url`).
   - Relevant entries:
     - Balance (`余额信息`): `https://ykth5.swun.edu.cn/menu/menu.do?menu=data`
     - Bills (`账单查询`): `https://ykth5.swun.edu.cn/menu/menu.do?menu=bill`

2. **`menu.do` → `function.do` navigation (no private JS SDK required)**:
   - Load `https://ykth5.swun.edu.cn/menu/menu.do?menu=data` in the offscreen `WebView`.
   - Initial HTTP 412 (Ruishu WAF) resolves automatically inside the `WebView` and reloads to HTTP 200.
   - Read `window.timestamp` (`<expire>`) via `evaluateJavascript`.
   - Navigate directly to:
     `/menu/function.do?expire=<timestamp>&stu_code=<acco_id>&acco_id=<acco_id>&school_id=<school_id>&menu=<menu>`
   - Does not depend on `mc-sdk.2.0.3.js`.

3. **Balance and status HTML (`function.do?...&menu=data`)**:
   - Located inside `<form id="dataForm">` `.list-item > p`:
     - Account status: `帐户状态：<input class="input-border-none" ... value="<status>" type="text" readonly="readonly">`
     - Account balance: `账户余额：<input class="input-border-none" ... value="<amount>元" type="text" readonly="readonly">`
   - Parser tolerates both `账户` and `帐户` variants, converts decimal yuan via `BigDecimal` to integer `Long` fen, and ignores PII fields (`用户编号`, `用户姓名`, `所属部门`, `用户性别`).

4. **Transactions JSON (`function.do?...&menu=bill` → `POST /bill/fun_bill.do`)**:
   - Inside the `function.do?...&menu=bill` page context, execute an in-page `POST /bill/fun_bill.do` with form parameter `date=null` (today's transactions).
   - Server responds with `{"bill": [{"area", "clientNo", "consumeAmount", "consumeTime", "generalOperateTypeName", "tradeBranchName"}]}` (may carry `Content-Type: text/html;charset=UTF-8`).
   - `consumeAmount` is in yuan and parsed via `BigDecimal` to integer `Long` fen.

## 3. Pure JVM Layer (`android/core-campus`)

Package: `edu.swun.aci.campus.ecard` (zero `android.*` imports).

- `EcardModels.kt`: `EcardSummary`, `EcardTransaction`, `EcardMenuEntry`, `EcardUiState` (`Idle`, `Loading`, `Ready`, `Error`).
- `EcardSource.kt`: seam interface (`fetchMenu()`, `fetchBalance(menuUrl)`, `fetchTransactions(menuUrl)`).
- `EcardMenuParser.kt`: parses `getYktMenu.htm` `list[]` and locates `menu=data` and `menu=bill`.
- `EcardBalanceHtmlParser.kt`: extracts balance (`balanceFen: Long`) and status (`statusText: String?`), discarding all PII fields.
- `EcardBillParser.kt`: parses `fun_bill.do` JSON `bill[]`, tolerating empty list and unknown fields.
- `EcardReader.kt`: deep module owning `StateFlow<EcardUiState>`, refresh orchestration with stale-request generation guard, and `reset()` on account switch.

## 4. Android Adapter (`android/app`)

- `EcardWebBridge.kt` (`edu.swun.aci.app.web`):
  - Implements `EcardSource`.
  - Strict HTTPS host allowlist: `ykth5.swun.edu.cn`, `app.swun.edu.cn`.
  - Resolves `menu.do` → `window.timestamp` → `function.do`, extracts balance HTML, and executes in-page `POST /bill/fun_bill.do`.
  - Uses `WebViewLifecycle.release(...)` in `finally` (never calls `WebView.pauseTimers()`).
  - Provides scoped cookie clearing for `ykth5.swun.edu.cn` only (never `removeAllCookies()`).

## 5. Rollout Split

- **PR 1 (this change)**: Finalized spec (`docs/specs/ecard-readonly-v1.md`), pure JVM `core-campus` e-card module + unit tests, Android `EcardWebBridge` adapter.
- **PR 2 (follow-up)**: `EcardScreen` Compose UI, `DockId.CARD` wiring in `HomeScreen.kt` / `AppRoot.kt` / `MainActivity.kt`, and device verification.

## 6. v1.1 Payment Code Extension (Read-Only QR)

- **Scope**: Read-only campus e-card payment QR code (`POST /qrcode/queryCardInfo.do` inside `ykth5.swun.edu.cn` same-origin WebView context). No recharge, transfer, loss report, freeze, or password change endpoints.
- **Dynamic menu discovery**: `EcardMenuParser.findPaymentCodeEntry(entries)` matches entry names (`付款码` / `二维码` / `校园码` / `扫码支付`) or URL keywords (`menu=qrcode` / `qrcode` / `/qr` / `qr=` / `menu=pay` / `paycode`).
- **Response handling**: `EcardPaymentCodeParser` trims whitespace, rejects blank/HTML/JSON/invalid strings, and wraps the 22-char plain-text code in `EcardPaymentCode` (with redacted `toString()`). Code values stay in memory only and are never written to logs, disk, or crash reports.
- **Lifecycle & UX**:
  - `EcardReader.refreshPaymentCode()` is decoupled from balance/bill `refresh()` and clears on `reset()`.
  - Balance card keeps a clean header without a `付款码 / 翻回卡面` button. On first visit, a one-time capsule hint (`点击卡面以翻转`) appears below the card face, backed by a non-sensitive boolean (`ecard_flip_hint_seen`) in `SharedPreferences`; flipping once hides it permanently.
  - The top bar (`EcardTopBar`) remains fixed while the entire body below it performs a 3D Y-axis flip (`cameraDistance = 12f * density`, back face compensated by `rotationY = 180f` so QR modules are never mirrored). On the back face, the title crossfades to `付款码`, the left back button flips back to the front (`一卡通`), and the balance refresh icon is hidden. Reduced-motion mode falls back to a crossfade with no 3D rotation.
  - Flip state is hoisted to `AppRoot` (`ecardPaymentCodeFlipped`): system back flips back to the front face without exiting the e-card page; leaving the e-card page resets it automatically. The standalone `SecondaryPage.Campus.ECARD_PAYMENT_CODE` route is removed.
  - 60-second countdown uses a concentric rounded-square progress frame drawn closely around the white QR quiet zone (`Path` + `PathMeasure`, starting at top-center clockwise in `AppColors.Primary` over `AppColors.Line`), keeping pure white/black QR modules in both light and dark modes with zero overlap.
  - In `Ready` state, tapping the QR code or blank background flips back to the front; a small independent `刷新` button beside the countdown refreshes the code without flipping. In `Expired` or `Error` state, tapping the card retries fetching the code while tapping the blank background, top bar back, or system back flips back.
  - Refresh failure before expiry keeps the current valid code with a soft retry hint; expiry immediately masks and hides the old code.
  - `FLAG_SECURE` and full brightness (`1.0f`) are applied while flipped to the payment code back face and restored immediately when flipped back or leaving the e-card page.
  - Backgrounding pauses the countdown; resuming with `<= 5s` remaining or expired triggers an immediate refresh.

## 7. v1.2 Custom Card Face

- **Entry & Front Card Purity**: Front card face (`1536 × 969`) stays completely clean with no badges or icons; tapping still flips to the payment code. A subtle card-face icon sits next to the refresh button in `EcardTopBar` on the front face only (hidden on the payment code back face).
- **5 Curated Presets**: `CLASSIC_RED` (default, brand red gradient & rings), `AMBER_GOLD` (warm amber & diagonal stripes), `CELADON_GREEN` (fresh teal & wave arcs), `DUSK_BLUE` (deep dusk blue & orbit rings), `INK_MINIMAL` (matte charcoal & hairline frame). Preset colors are exposed as derived properties on `AppPalette` (zero extra JVM constructor slots, zero hardcoded colors outside `AppPalette.kt`).
- **System Photo Picker & Crop**: Uses `ActivityResultContracts.PickVisualMedia` (zero storage permissions). Selected images open an inline `1536 × 969` crop pane with pinch-to-zoom and single-finger pan computed by pure function `computeCropRect(...)`.
- **Local Persistence & Safety**: Cropped JPEGs are stored strictly inside `context.filesDir/ecard_faces/` (up to 10 images, oldest evicted on overflow) and never uploaded. Selection (`preset:<id>` or `custom:<filename>`) persists in `SharedPreferences("ecard_prefs")` under `selected_card_face`. Missing/corrupt files or unsafe filenames automatically fall back to `CLASSIC_RED`.
- **Navigation & Back Contract**: `ecardFacePickerOpen` and `ecardSelectedFace` are hoisted to `AppRoot`, where system back closes the picker before exiting the e-card screen (no `BackHandler` in child screens).
