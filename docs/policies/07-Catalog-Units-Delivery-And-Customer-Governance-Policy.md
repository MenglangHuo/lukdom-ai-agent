# Global Catalog, Packaging Units, Delivery & Customer Governance Policy (`CRM-POL-CAT-DEL-007`)

- **Policy Code**: `CRM-POL-CAT-DEL-007`
- **Scope**: `GLOBAL` Platform Baseline (Applies to all Bronx CRM companies; company-specific uploaded policies take precedence for that company)
- **Domain Alignment**: `ProductVariant`, `ProductUnit` / `UnitConversionService`, `PriceHistory`, `DeliveryServiceImpl`, `Customer`, `Supplier`, `Feedback`

---

## 1. Catalog, Multi-Unit Conversions & Pricing Integrity

| English Term | Khmer Chat Equivalent | System / Rule Anchor |
|---|---|---|
| SKU / Product Variant | លេខកូដទំនិញ (`SKU`) / ប្រភេទទំនិញ | `ProductVariant` (`active`, `sku`, `barcode`) |
| Unit Conversion (`Box` → `Pcs`) | ឯកតាគិតចំនួន (កេស → ដុំ/ប្រអប់) | `ProductUnit.baseQuantity` / `conversionRate` |
| Floor / Minimum Price | តម្លៃអប្បបរមា (ហាមលក់ក្រោមថ្លៃ) | `Product.minimumPrice` (`VAL-COND-02`) |
| Price History | ប្រវត្តិផ្លាស់ប្តូរតម្លៃ | `PriceHistory` audit trail |
| Delivery / Province Zone | ការដឹកជញ្ជូន / ខេត្ត-ក្រុង | `Delivery`, `primaryProvinceCode`, `provinceCodes` |
| Customer Feedback / Complaint | មតិយោបល់ / ពាក្យបណ្តឹងអតិថិជន | `Feedback` (`Template`, `Submission`) |

1. **Base Units & Packaging Multipliers (`UnitConversionService`)**:
   - All warehouse inventory (`Stock.quantity`, `reservedQuantity`, `soldQuantity`) is stored in **base units** (`baseQuantity = 1`).
   - Orders, imports, supplier returns, transfers, and stock adjustments may specify a higher packaging unit (`Box`, `Carton`, `Pack`), which converts atomically via `inputQty × ProductUnit.baseQuantity` (only `active` `ProductUnit` links are accepted).
   - Selling/unit multipliers on open order lines are **frozen at order creation** so future packaging ratio edits never corrupt in-flight orders.
2. **Minimum Price & Catalog Lifecycle Guards**:
   - Line selling prices on sales orders cannot fall below `product.minimumPrice × multiplier` (`VAL-COND-02`) unless explicitly authorized by an exception/discount rule.
   - Inactive products or variants (`active == false`) cannot be added to new orders, adjusted manually via `adjustStock`, or imported.
3. **Price History Traceability (`PriceHistory`)**:
   - Selling price changes and cost movements remain auditable over time so historical invoices preserve their original `unitPrice` and frozen `unitCostSnapshot`.

---

## 2. Delivery Coverage & Level-3 Fulfillment Operations

1. **Company Delivery Configuration (`DeliveryServiceImpl`)**:
   - Each company defines delivery channels/zones bound to a validated `primaryProvinceCode`, optional secondary `provinceCodes`, and optional GPS coordinates (`lat`, `lng`).
   - Delivery routes and records are strictly tenant-owned (`companyId`) and soft-deactivated (`deactivate()`) rather than hard-deleted to preserve order shipment history.
2. **2-Level vs. 3-Level Order Fulfillment Stock Trigger**:
   - **2-Level Approval**: Physical stock leaves the warehouse (`convertReservedToSold`) at `STOCK_VERIFIED → APPROVED`.
   - **3-Level Delivery Workflow**: Physical stock remains `reserved` while awaiting carrier dispatch and converts to `sold` when dispatched (`APPROVED → SHIPPED`), followed by `DELIVERED` confirmation.
   - **Failed Delivery / Cancellation**: Orders cancelled or voided before physical dispatch release only `reservedQuantity` (`RELEASE` movement; never artificially inflating physical shelf stock).

---

## 3. Customer Tiers, Suppliers & Feedback Governance

1. **Customer Master & Credit Standing**:
   - Every customer record is scoped to one company (`company_id`), tracks `customerType` / tier, contact info, tax/business identifiers, and `creditLimit`.
   - Credit exposure (`Unpaid Receivables + New Order Net Total <= Credit Limit`) is enforced at order posting/approval (`VAL-COND-05`).
2. **Supplier Governance (`Supplier`)**:
   - Procurement imports and supplier returns must reference an active `Supplier` belonging to the same company; inactive or cross-tenant suppliers are rejected.
3. **Customer Feedback & Service Quality (`Feedback` Templates & Submissions)**:
   - Companies can collect structured customer evaluations (`Template`, `Question`, `EvaluationSubmission`) tied to orders, deliveries, or support cases to track fulfillment defects, broken-on-delivery claims, and SLA resolution times.
