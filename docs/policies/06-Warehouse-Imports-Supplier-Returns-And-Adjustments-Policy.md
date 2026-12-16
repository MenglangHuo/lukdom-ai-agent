# Global Warehouse Imports, Supplier Returns, Cost Recalculation & Stock Adjustment Policy (`CRM-POL-INV-006`)

- **Policy Code**: `CRM-POL-INV-006`
- **Scope**: `GLOBAL` Platform Baseline (Applies to all Bronx CRM companies; company-specific uploaded policies take precedence for that company)
- **Domain Alignment**: `ImportServiceImpl`, `SupplierReturnServiceImpl`, `SupplierReturnValidator`, `StockOperationsServiceImpl`, `StockAdjustmentServiceImpl`

---

## 1. Purpose & Key Bilingual Glossary

This baseline defines exact operational rules, status flows, quantity guards, and **Moving Weighted Average Cost (`MAC` / `avgCost`)** calculations for procurement imports, supplier returns (full and partial), stock adjustments (lost, broken, damaged, found, physical count), and warehouse transfers.

| English Term | Khmer Chat Equivalent | System / Rule Anchor |
|---|---|---|
| Procurement Import / Stock-In | ការនាំចូលទំនិញ / បញ្ចូលស្តុក | `IMPORT`, `directImportToStock`, `receiveImport` |
| Supplier Return (Full / Partial) | ការបញ្ជូនទំនិញត្រឡប់ទៅអ្នកផ្គត់ផ្គង់ (ទាំងស្រុង / មួយផ្នែក) | `SUPPLIER_RETURN`, `RETURNED` vs `PARTIAL_RETURNED` |
| Moving Average Cost (`MAC`) | ថ្លៃដើមមធ្យម (`avgCost`) | 4-decimal `RoundingMode.HALF_UP` |
| Stock Adjustment (Lost / Broken) | ការកែសម្រួលស្តុក (បាត់បង់ / ខូច / បែកបាក់) | `ADJUSTMENT` (`DECREASE` vs `INCREASE`) |
| Physical Stock Take | ការរាប់ស្តុកជាក់ស្តែង | `STOCK_TAKE`, `lastStockTakeDate` |
| Inter-Warehouse Transfer | ការផ្ទេរស្តុករវាងឃ្លាំង | `TRANSFER_OUT` / `TRANSFER_IN` |

---

## 2. Inbound Procurement Imports (`Import`)

1. **Two Receiving Workflows**:
   - **Direct Import (`directImportToStock`)**: Transitions immediately to `COMPLETED`, creates default warehouse allocation, and adds all items directly into the target warehouse stock in one transaction.
   - **Staged Multi-Warehouse Import (`createImport` → `receiveImport`)**: Starts as `DRAFT`; total warehouse allocations per `(variantId, unitId)` must equal the import item quantity (`SUM(allocatedQuantity) == item.quantity`). Warehouses receive deliveries incrementally via `receiveImport`.
2. **Good vs. Damaged Quantity on Receiving (`receiveImport`)**:
   - For each warehouse line, `goodReceivedQuantity = receivedQuantity - damagedQuantity`.
   - Stock is incremented **only by the good incremental delta**: `deltaGoodQty = currentGoodQty - previousGoodQty`.
   - Damaged-on-arrival units (`damagedQuantity`) are recorded on the import receipt for supplier claim/audit and **do not** enter sellable `Stock.quantity` or inflate `MAC`.
3. **Inbound Moving Average Cost (`MAC`) Update**:
   - Every good receipt converts `inputQuantity × unit.baseQuantity` into base units and updates `Stock.avgCost` (4 decimals, `HALF_UP`):
     - `MAC_new = ((qtyBefore × avgCostBefore) + (addedQty × inboundUnitCost)) / (qtyBefore + addedQty)`

---

## 3. Return to Supplier (`SupplierReturn`) — Full vs. Partial & Cost Recalculation

### 3.1 Eligibility & Preconditions (`SupplierReturnValidator`)
1. **Returnable Parent Import Statuses**: Returns are permitted **only** when the source `Import` is in `COMPLETED`, `VERIFIED`, or `PARTIAL_RETURNED` status. `DRAFT`, `CANCELLED`, or already `RETURNED` imports are rejected.
2. **Configurable Return Window**: Controlled by tenant setting `inventory.supplier_return_window_days` (`0` = unlimited). Returns submitted after `finalizationDate + windowDays` are blocked.
3. **Cumulative Returnable Quantity Guard**:
   - For every `ImportItem`, `alreadyReturnedQty` sums all non-`REJECTED` return quantities (`PENDING`, `APPROVED`, `COMPLETED`).
   - `remainingReturnableBaseQty = importItem.quantity - alreadyReturnedQty`.
   - Attempting to return more than `remainingReturnableBaseQty` (even across multiple lines in one request) is rejected (`400 Bad Request`).
4. **Live Warehouse Availability & Lock Check**:
   - Acquires pessimistic `SELECT ... FOR UPDATE` locks on target warehouse stock rows.
   - Unless `inventory.allow_negative_stock = true`, `availableQuantity (quantity - reservedQuantity)` **must be `>= returnQty`** (you cannot return units already reserved by `POSTED` customer orders).

### 3.2 Full Return vs. Partial (Selective) Return Cases
1. **Full Return (`returnAll = true` or empty `items` list)**:
   - Automatically selects `remainingReturnableBaseQty` for every `ImportItem` that still has remaining returnable units (`> 0`).
   - Once completed, `isImportFullyReturned` evaluates `true` and parent import status transitions to **`RETURNED`**.
2. **Partial / Selective Return (`returnAll = false` with explicit `items`)**:
   - Allows returning specific SKUs/quantities (with unit conversion `quantity × unit.baseQuantity`) up to each line's `remainingReturnableBaseQty`.
   - After completion:
     - If **any** line item on the parent import still has `remainingReturnableBaseQty > 0`, parent import transitions to **`PARTIAL_RETURNED`** (additional partial returns remain allowed later within the return window).
     - Once the final remaining units are returned across subsequent partial returns, parent import automatically transitions from `PARTIAL_RETURNED` → **`RETURNED`**.

### 3.3 Approval Workflows
- **Two-Phase (`createSupplierReturn`)**: Creates `SupplierReturn` in `PENDING` status with **zero stock deduction**. Physical stock is deducted only when an authorized approver executes `approve` (`PENDING -> COMPLETED`). If `reject` (`PENDING -> REJECTED`), stock remains untouched and the reserved return quota is freed.
- **Auto-Approved (`createSupplierReturnAutoApproved`)**: For pre-authorized roles, creates, deducts physical stock, updates `avgCost`, and transitions immediately to `COMPLETED` in one transaction.

### 3.4 How Cost (`MAC` / `avgCost`) Is Recalculated on Supplier Return
When `deductStockForSupplierReturnBatch` executes:
- `qtyAfter = qtyBefore - returnQty`
- `returnUnitCost = importItem.unitCost` (or current `avgCostBefore` if null)
- **If `qtyAfter > 0`**:
  - `totalValueBefore = avgCostBefore × qtyBefore`
  - `returnedValue = returnUnitCost × returnQty`
  - `totalValueAfter = MAX(0, totalValueBefore - returnedValue)`
  - `newAvgCost = totalValueAfter / qtyAfter` *(scale `4`, `RoundingMode.HALF_UP`)*
- **If `qtyAfter == 0`**:
  - `newAvgCost = 0.0000`
- Records `StockMovementType.SUPPLIER_RETURN` with `quantityChange = -returnQty`, `unitCost = returnUnitCost`, `avgCostBefore`, and `avgCostAfter`.

**Worked Cost Recalculation Examples**:
1. **Partial Return Example**:
   - Existing stock: `100` units @ `$50.0000` (`$5,000.00` value) + New import: `100` units @ `$70.0000` (`$7,000.00` value) → Stock is now `200` units @ `avgCost = $60.0000` (`$12,000.00` total value).
   - Partial return of `50` units from the `$70.0000` import:
     - `qtyAfter = 200 - 50 = 150`
     - `totalValueAfter = (60.0000 × 200) - (70.0000 × 50) = $12,000.00 - $3,500.00 = $8,500.00`
     - `newAvgCost = $8,500.00 / 150 = $56.6667`
2. **Full Return / Zero Remaining Example**:
   - Stock `50` units @ `$70.0000`; return all `50` units → `qtyAfter = 0` → `newAvgCost = $0.0000`.
3. **Edge-Case Floor Guard**:
   - If `returnedValue > totalValueBefore` (e.g., mixed prior sales shifted pool value), `totalValueAfter` is clamped to `$0.0000` (never negative cost).

---

## 4. Stock Adjustments (Lost, Broken, Damaged, Found) & Physical Stock Take

### 4.1 Manual Stock Adjustment (`adjustStock`)
- **Adjustment Types (`AdjustmentType`)**:
  - `DECREASE` *(default)*: Reduces physical stock for **lost/missing items, broken/damaged goods in warehouse, expired stock, theft, or scrap**.
  - `INCREASE`: Adds physical stock back for **found items or upward counting corrections**.
- **Validation & Safety Guards**:
  - **Active Variant Guard**: Inactive variants (`variant.active == false`) cannot be adjusted.
  - **Non-Negative Physical Guard**: `currentQty + netEffectiveAdjustment >= 0` is strictly enforced (`InsufficientStockException` if negative).
  - **Reservation Protection Guard**: When `inventory.allow_negative_stock = false`, a `DECREASE` adjustment must satisfy `(currentQty + netEffectiveAdjustment) >= reservedQuantity` so broken/lost write-offs cannot consume stock already reserved for `POSTED` orders.
  - **Audit & Reason Tracking**: Persists `StockMovementType.ADJUSTMENT` and an `AuditLog` entry (`entityType = STOCK_ADJUSTMENT`) capturing reason code, unit conversion (`qty × baseQty`), and operator notes.
- **Cost Impact on Lost / Broken / Found Adjustments**:
  - Manual `adjustStock` and `performStockTake` **preserve `Stock.avgCost` unchanged** (`avgCostAfter = avgCostBefore`).
  - Financial shrinkage loss / write-off expense for lost or broken units equals `adjustedBaseQty × avgCostBefore`.

### 4.2 Physical Stock Take (`performStockTake`)
- Locks target warehouse stock rows under `SELECT ... FOR UPDATE`, converts counted unit quantities to base units, overwrites `Stock.quantity = countedInBaseUnits`, stamps `lastStockTakeDate`, keeps `avgCost` unchanged, and logs `StockMovementType.STOCK_TAKE` with `quantityChange = countedInBaseUnits - before`.

---

## 5. Inter-Warehouse Transfers (`transferStock`)

1. Source and destination warehouses must belong to the company and cannot be identical (`fromWarehouseId != toWarehouseId`).
2. Locks both stock rows in **ascending `stock.id` order** (`SELECT ... FOR UPDATE`) to guarantee deadlock-free concurrency.
3. Validates `srcStock.availableQuantity >= effectiveTransferQty`.
4. **Cost Rule Across Warehouses**:
   - Source warehouse deducts `effectiveTransferQty` (`TRANSFER_OUT`); **source `avgCost` stays unchanged**.
   - Destination warehouse adds `effectiveTransferQty` (`TRANSFER_IN`) at source `srcAvgCost` and **recalculates destination `MAC`** using:
     `dstAvgCost_new = ((dstAvgCostBefore × dstQtyBefore) + (srcAvgCost × transferQty)) / (dstQtyBefore + transferQty)`
