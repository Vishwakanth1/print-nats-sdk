# Parity matrix — SDK vs MerchantApp legacy print code

Baseline: MerchantApp **`Release-27.4`** (HEAD `ecf6b814c`, 2026-09-23). Work started on `Release-25.1`; the
checkout moved to 27.4 mid-session and everything was re-checked: KOT templates (PrintUtil/StarPrintUtil) pass
parity on 27.4, `PrintFrameworkModule` differs only by Toast→uiToast, `useFCMNotificationHandler` 27.4 dropped the
`sortOrder` override (the port already matches 27.4), receipts are ported from 27.4 (see receipt-port-notes.md).
Re-checked against MerchantApp **`Release-35.5-p`** (HEAD `1802ab083`, 2026-10-30) when KOT Template 6 was
ported: the whole suite passes on that branch, so templates 1–6 (thermal and Star) now match 35.5-p.
Point the tests at any branch with `-PmerchantAppDir=<checkout>`.
Verified by `:parity` tests, which compile the
**real, unmodified** MerchantApp sources (synced read-only into `parity/build/legacy-src`) and run them
on the JVM next to the SDK.

```bash
JAVA_HOME=~/.jenv/versions/11 ./gradlew :parity:testDebugUnitTest            # MerchantApp at ../MerchantApp
JAVA_HOME=~/.jenv/versions/11 ./gradlew :parity:testDebugUnitTest -PmerchantAppDir=/path/to/MerchantApp
```

## Coverage

| Area | Legacy | SDK | Check | Status |
|---|---|---|---|---|
| Thermal KOT T1 (legacy default) | `PrintUtil.getAsyncKotPrinter` | `ThermalKotRenderer` | byte-for-byte | ✅ |
| Thermal KOT T2 / T4 / T5 | `getAsyncKotPrinterT4Impl` + `buildKotLines` | `KotLines` + `ThermalKotRenderer` | byte-for-byte | ✅ |
| Thermal KOT **T6** — text mode (fallback) | `getAsyncKotPrinterT6` + `buildKotLines(orderHeader=true)` | same, `orderHeader` branch, no rasteriser | layout pinned by `KotT6ImageModeTest`; NOT byte-compared (deviations 3b, 3c) | ✅ by test |
| Thermal KOT **T6** — image mode (what ships) | `renderT6KotBitmap` at `d2228e6bb^` (MerchantApp's tip reverted it) | `spi/KotBitmapRenderer` → `T6KotBitmapRenderer` (Android Canvas / desktop Java2D) | line roles unit-tested; the bitmap needs a Canvas, so JVM coverage is the desktop twin + a real print | ✅ deliberate divergence from the tip |
| Thermal KOT "3" | falls through to T1 (no thermal T3) | same — falls through to T1 (QA #117, 2026-12-02; the SDK's own thermal T3 was removed) | byte-for-byte vs legacy with templateNo 3 | ✅ |
| Star KOT T1–T6 | `StarPrintUtil.printStarKot*` | `StarKotTemplates` (mechanical port) | ICommandBuilder call-for-call | ✅ |
| Modifier font size (`uiFeatureFlags.kotModifierFontSize`) | `kotModifierSize` — Star T5/T6 only; thermal T2–T5 size modifiers with the item | `KotText.kotModifierSize` | call-for-call across the size ladder | ✅ |
| Default template (blank `templateNo`) | JS fallback `"1"` | `"1"` (was `"3"` until QA #117) | unit | ✅ |
| Receipt payload (printNetworkReceipt + optimizeReceiptData) | JS (27.4) | `ReceiptPayloadBuilder` | 16 unit tests, values derived from JS | ✅ (see receipt-port-notes.md) |
| Receipt / EOD rendering | `PrintUtil.getAsyncEscPosPrintReceipt` / `getAsyncEODPrinter` | Android: the same code copied mechanically (`android/legacy`), captured to bytes | by construction; device check pending | ✅ Android / ⏳ desktop (Java2D) |
| Printer IP rediscovery | `showAlert` → `SubnetDevices` MAC match → `updatePrinterIP` + `updateIPAddress` event → `retryPrintWithNewIp` (receipts only) | `discovery/PrinterRediscovery` + `MacLocator` (/24 sweep, ARP cache: /proc/net/arp, `ip neigh`, `arp -a`) → `onPrinterAddressChanged` → host EditPrinter; failed receipts of that printer re-queued | unit (`DiscoveryTest`) | ✅ (see notes below) |

Fixture matrix: 5 templates (1, 2, 4, 5, 6) × {58 mm, 80 mm} × {take-out master, dine-in station w/ table/guests/batch note/KOT no/buzzer,
customer + reprint + scheduled + unpaid + customization count, voided + event + order source, online card+cash payment,
raw kotFontStyle, kotFont 1} + 14 item sizes + 6 modifier sizes + 4 text cases ≈ 190 thermal cases; Star adds T3 variants × {CP998, UTF-8} ≈ 440 cases.
Mutation-checked: changing one byte/string in either renderer fails the suite.

## Deliberate deviations (fix-forward)

| # | Where | Legacy behaviour | SDK behaviour |
|---|---|---|---|
| 1 | Thermal T2–T5 footer | card `last4` with `<4` chars → `StringIndexOutOfBounds`, KOT not printed | printed as-is (same guard Star already had) |
| 2 | Thermal T1 | `kotFontStyle == null` → NPE, KOT not printed | treated as empty |
| 3 | Template dispatch | blank `templateNo` → T1 (JS default "1"); native Star path NPEs on null | blank → T1 (QA #117; was T3) — no NPE |
| 3c | Thermal T6 item / modifier spacing | `1 Chicken Biryani`, group flush left, option `" "+count+" "+name`, note indent 2 | quantity→name gap 2, group indent 2, option indent 3 with a 2-space gap after the count, note indent 3; no count ⇒ no leftover gap (user 2026-10-30). T1–T5 unchanged |
| 3b | Thermal T6 print mode | MerchantApp's 35.5-p TIP prints T6 as firmware text (`d2228e6bb` deleted the bitmap renderer) | T6 prints as ONE BITMAP again, restoring `d2228e6bb^`, at the user's request — text mode stays as the fallback when no rasteriser is configured, and that fallback is what the parity suite checks |
| 3a | Thermal T6 "Printed:" time | `PrintUtil` reads the wall clock inside `buildKotLines` | the renderer's injected `nowMillis` (same as the 45-min freshness guard) — identical output, but a rendered ticket is reproducible |

### Print queue (`core/queue`, milestone 4)

**Defaults = legacy behaviour.** Items 4, 5, 8 are implemented but OFF until reviewed; 6 and 7 are internal only.

| # | Legacy (`PrintFrameworkModule`) | SDK option (default → recommended) |
|---|---|---|
| 4 | Any non-physical failure auto-retries (incl. "Failed to send data" — bytes may already have printed) | `RetryPolicy.retryAmbiguous` true → **false**: possible duplicate goes to the Failed queue instead |
| 5 | A dead printer: every queued KOT burns 4 attempts + timeouts | `PrintQueue.setBreaker(threshold, cooldown)` 0 (off) → **2, 60 s**: first job keeps legacy timing, later jobs wait and print when the printer is back |
| 8 | Manual retry keeps the retry count | `setResetRetriesOnManualRetry` false → **true** |
| 6 | Stale (45 min) KOT reported as success | Internal status SKIPPED; status publisher reports it as "print completed" (legacy-compatible) |
| 7 | Success deletes the DB row | Row kept as SUCCESS for diagnosis (host prunes); not visible to staff |

Unchanged: per-printer serial lanes, retry → back of that printer's lane, KOT 3× linear 1/2/3 s, receipt 5× 15 s,
physical faults never auto-retried (incl. "printer not reachable"), 150 s watchdog, crash recovery resets
IN_PROGRESS → PENDING and resumes in orderNo, sortOrder order, failure categories.
MerchantApp's `PrintFrameworkModuleRetryTest.transientFailuresStillAutoRetry` is stale (the code intentionally
made "printer not reachable" a physical fault); `FailureClassifierTest` follows the code.

### NATS (`core/nats`, milestone 5a)

| # | Legacy (`NatsConnectionService`) | SDK `NatsClient` |
|---|---|---|
| 9 | Status publishes buffered during a network blip are only flushed on a *fresh* connect; jnats reconnects the same connection transparently, so they stayed unsent until app restart | Also flushed on RECONNECTED/RESUBSCRIBED and after any successful publish (found by `NatsClientIT`) |
| 10 | JetStream ack when JS reports done (sometimes before printing finished — `FCMService.tsx:1314` not awaited); no-messageId messages acked on receipt | Pipeline acks after the job is persisted (milestone 5b) |

Unchanged: stream PRINTKOT, bind to BE durable consumer = deviceId, consumer-only stopgap self-provision,
testMode provisioning, PRINTEVENTSTATUS stream (2 d), `printack.<deviceSubject>` core-NATS receipt ack,
5→30 s backoff, infinite client reconnects, 200-entry publish buffer (oldest dropped), status subscription
own-subject vs whole-location for master, history replay, JSON shape of status events (`StatusPublisher`).

### Pipeline + rules (`core/pipeline`, `core/rules`, milestones 5b/5c)

Ported behaviour-preserving from `useFCMNotificationHandler.tsx` (PRINT_RECEIPT, REPRINT_STATION_KOT),
`useNetworkPrintService.tsx` (KOT/edit-KOT payload), `useOrderPrintService.tsx` (branchName guard, dedupe),
`FCMService.tsx` (received event, dedup, orderNo gate) and native `printKot` (master + station routing).
Covered by `RulesTest`, `PrintPipelineTest`, `EndToEndIT`.

| # | Legacy | SDK |
|---|---|---|
| 11 | Duplicate NATS deliveries never acked (redelivered until ackWait) | Acked and dropped |
| 12 | Dedup marked *before* handling; a crash mid-handle lost the print | Recorded → acked → processed; unprocessed records replayed on start; deterministic job ids (no double queue) |
| 13 | 2 s KOT dedupe window keyed per order/batch (not station) — also dropped a second station's REPRINT_STATION_KOT within 2 s | Window applies only to host-UI prints; NATS messages dedupe by message id |
| 14 | Fetch failure → item-less object → silent TypeError | Skipped with a logged reason |
| 15 | `format(new Date("undefined…"))` RangeError aborted the whole KOT | Field printed empty |
| 16 | One physical printer with several station tags = several independent queues (concurrent sends to one device) | One lane per physical printer (connection + address) |
| 17 | Reprint jobs without `locationId` in their data were not published | Falls back to the configured location |
| 18 | Blank `templateNo` → "1" | → "1" (was "3"; back to MerchantApp for QA #117) |
| 19 | Swiggy / Zomato (UrbanPiper, group `T`) KOT and receipt order type printed "-" (no `T` case) | "Delivery" / "Pickup" from `orderSourceDetail.orderMode` when `serviceProvider` is URBANPIPER (CRWN-817 / CRWN-860); every other order unchanged. Their KOT header prints the order type: `orderSourceName` is sent empty (CRWN-836) |
| 20 | Scheduled order KOT printed "Pickup <time>" for every order type | "Delivery <time>" for a delivery order (order type S or an order type label containing "Delivery"), "Pickup <time>" otherwise; all KOT templates (QA #67) |
| 21 | Swiggy / Zomato KOT headed by the order type ("Delivery") on legacy thermal Template 1 (also the default and Template 3) and every Star template | The platform ("Swiggy" / "Zomato") heads the ticket on every KOT template, as on Templates 2/4/5/6 since 30 Nov (lead); other orders unchanged (dev-beta QA #3) |

IP rediscovery notes: same trigger (a receipt's final failure on a LAN printer stored as `ip|mac`) and same
retry scope (receipts only; `rediscovery().setIncludeKot(true)` extends it to KOTs — off by default). Differences:
not triggered for paper-out / cover-open / mechanical faults (the printer answered, so its IP is fine); one scan per
printer per 60 s; only that printer's failed receipts are re-queued (legacy re-queued every failed receipt); the new
IP is kept locally (`ipOverrides`, persisted) until the backend device list reports it, so a restart before the
EditPrinter save doesn't fall back to the dead IP. Both legacy and SDK depend on reading the ARP cache, which
Android 10+ can deny to apps targeting API 29+ — then the scan logs "ARP cache not readable" and nothing changes.

Kept on purpose (legacy quirks): PRINT_RECEIPT fetch passes no messageId (no BE ack-on-getOrder); edit/void
KOTs carry no messageId; edit KOT reads `theme.kotFontStyle` (not uiFeatureFlags) and prints the order time as
ETA on templates 2–5; `isFlushDB` silently clears queued/failed jobs.

## Known legacy defects carried over verbatim (not yet fixed — decide before MerchantApp cut-over)

| # | Where | Defect |
|---|---|---|
| A | Star T1 (`printStarKot`) | `receipt.getFooter().getLine1()` NPE when `footer` is missing (JS always sends it today; NATS-only paths may not) |
| B | All templates | 45-minute freshness guard silently drops stale KOTs; SDK surfaces it as a skip reason instead of silent success |
| C | Thermal T1 | `kotAlignmenet` "TEXT_ALIGN_LEFT" branch compares against `kotFont` (dead code; both branches LEFT) |

- **EOD slip heading** — MerchantApp prints "Cash Reconcilitation"; the SDK prints the corrected "Cash Reconciliation" (`legacy/.../PrintUtil.java`). Intentional text divergence.
- **GST on the receipt** (2026-10-30, maghilOrder `offlineWebRelease-4.2-gst` parity) — three intentional divergences in
  `legacy/.../PrintUtil.java`, applied to the Android copy AND, by hand, to the desktop copy:
  1. the restaurant tax-id line is labelled `GST No: ` (MerchantApp: `GSTIN `); `FSSAI ` is untouched;
  2. a `Customer GST No: <receipt.customerGstNo>` line prints right after the customer name/phone on all four
     receipt paths — `printReceipt`, `printReceiptTextJson` and both image generators. `customerGstNo` is new on
     `model/Receipt`, legacy `models/Receipt` and `pojo/ReceiptPojo`; `ReceiptPayloadBuilder` only emits the key
     when the order carries one, so a payload without it stays key-for-key `optimizeReceiptData`'s;
  3. **defect fix** — `caption[1]` was read without a length check, so a `caption` with no comma (GSTIN and no
     FSSAI) threw `ArrayIndexOutOfBoundsException`. Now guarded by `caption.length > 1`.
  These were first applied by hand to both copies; the desktop copy is now regenerated from the Android one
  again (`legacy/copy-from-android.sh` was fixed in the same series — see desktop-receipt-port-notes.md rule 7).
- **Ref No of a renumbered offline order** (2026-11-04, maghilOrder offline order-number sequencing) — a
  `Ref No #<receipt.offlineOrderNo>` line, absent in MerchantApp: the number a POS order was first printed with
  (`00013A`) before the outlet's master gave it the shared number. Printed on all four receipt paths, under the
  order number — `printReceipt` (centered, normal size, under `#orderNo`), `printReceiptTextJson` (under
  `#orderNo`) and both image generators (right-aligned, under the `Order #` info row). `offlineOrderNo` is new on
  `model/Receipt`, legacy `models/Receipt` and `pojo/ReceiptPojo`; `ReceiptPayloadBuilder` only emits the key when
  the order carries one (and `ReceiptOptimizer` passes it through), so every other payload stays key-for-key
  `optimizeReceiptData`'s. Edited in the Android copy; the desktop copy regenerated with `copy-from-android.sh`.
