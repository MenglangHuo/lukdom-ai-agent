# Bronx CRM Global & Tenant Policy Catalog (`docs/policies`)

## How Global vs. Company-Specific RAG Policies Work

1. **Global Baseline Policies (`scope = GLOBAL`, `company_id IS NULL`)**:
   - Shared across **all companies** on the platform so baseline CRM workflows need only be indexed once.
   - Only **`ROLE_SYSTEM_ADMIN` / `SYSTEM_ADMIN`** can upload (`POST /api/v1/documents/upload?global=true` or `"global": true`), update, or delete global policies.
   - Company Admins and employees can search and read global policies automatically alongside their own company policies.

2. **Company-Specific Policies (`scope = COMPANY`, `company_id = <tenant>`)**:
   - Any company (`Company A`, `Company B`, etc.) can upload its own extra policies (in **Khmer**, **English**, or **mixed Khmer+English**) using `/super-admin/ai-policies` or `POST /api/v1/documents/upload` (`global=false`, default).
   - Company-uploaded policies stay **strictly isolated** to that company (`Company B` never sees `Company A`'s policies).
   - When a company-specific policy and a global baseline policy overlap or conflict, the **company-specific (`scope = COMPANY`) rule overrides the global baseline** for that company.

---

## Global Policy Index (`00`–`07`)

| # | File | Coverage |
|---|---|---|
| `00` | [00-CRM-Master-Company-Policy-Playbook.pdf](./00-CRM-Master-Company-Policy-Playbook.pdf) | Master fallback playbook spanning Orders, Invoicing, Payments, Stock, MAC, KPIs, Subscriptions & AI Governance |
| `01` | [01-Order-And-Sales-Operations-Policy.pdf](./01-Order-And-Sales-Operations-Policy.pdf) | Order creation, soft reservation, dual-approval, cancellations & Order AI tools |
| `02` | [02-Invoicing-Pricing-Discount-And-Tax-Policy.pdf](./02-Invoicing-Pricing-Discount-And-Tax-Policy.pdf) | Pricing, discounts, tax/VAT, invoicing, voiding & COGS snapshots |
| `03` | [03-Payment-Terms-Collections-And-Refund-Policy.pdf](./03-Payment-Terms-Collections-And-Refund-Policy.pdf) | Payment terms, cash collections, credit notes & refunds |
| `04` | [04-Inventory-Stock-And-Cost-Management-Policy.pdf](./04-Inventory-Stock-And-Cost-Management-Policy.pdf) | Available/reserved/physical stock invariants, MAC baseline & executive KPIs |
| `05` | [05-Subscriptions-Security-And-Governance-Policy.pdf](./05-Subscriptions-Security-And-Governance-Policy.pdf) | SaaS plans, RBAC, tenant isolation & AI safety/approval controls |
| `06` | [06-Warehouse-Imports-Supplier-Returns-And-Adjustments-Policy.md](./06-Warehouse-Imports-Supplier-Returns-And-Adjustments-Policy.md) | Staged/direct imports, damaged receipts, full vs. partial supplier returns, MAC recalculation formula, lost/broken stock adjustments, stock take & transfers (with EN↔Khmer glossary) |
| `07` | [07-Catalog-Units-Delivery-And-Customer-Governance-Policy.md](./07-Catalog-Units-Delivery-And-Customer-Governance-Policy.md) | Multi-unit packaging conversions, floor prices, price history, delivery zones/fulfillment, suppliers & customer feedback SLA (with EN↔Khmer glossary) |
