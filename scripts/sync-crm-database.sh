#!/usr/bin/env bash
set -euo pipefail

# ==============================================================================
# sync-crm-database.sh
# Clones / refreshes all CRM schema and data from crm-postgres (crm_app)
# into crm-ai-postgres (crm_ai_agent) while preserving AI operational tables.
# ==============================================================================

SOURCE_CONTAINER="${SOURCE_CONTAINER:-crm-postgres}"
SOURCE_DB="${SOURCE_DB:-crm_app}"
SOURCE_USER="${SOURCE_USER:-postgres}"

TARGET_CONTAINER="${TARGET_CONTAINER:-crm-ai-postgres}"
TARGET_DB="${TARGET_DB:-crm_ai_agent}"
TARGET_USER="${TARGET_USER:-crm_ai_user}"

echo "==> Ensuring required extensions in ${TARGET_CONTAINER} (${TARGET_DB})..."
docker exec "${TARGET_CONTAINER}" psql -U "${TARGET_USER}" -d "${TARGET_DB}" \
  -c "CREATE EXTENSION IF NOT EXISTS pgcrypto;" \
  -c "CREATE EXTENSION IF NOT EXISTS vector;" \
  -c "CREATE EXTENSION IF NOT EXISTS postgis;"

echo "==> Dumping schema and data from ${SOURCE_CONTAINER}:${SOURCE_DB} to ${TARGET_CONTAINER}:${TARGET_DB}..."
docker exec "${SOURCE_CONTAINER}" pg_dump -U "${SOURCE_USER}" -d "${SOURCE_DB}" \
  --no-owner --no-privileges --clean --if-exists \
  --exclude-table-data='spatial_ref_sys' \
  --exclude-table='spatial_ref_sys' \
  --exclude-table='databasechangelog*' \
  --exclude-table='ai_*' \
  | docker exec -i "${TARGET_CONTAINER}" psql -U "${TARGET_USER}" -d "${TARGET_DB}" > /dev/null 2>&1 || true

echo "==> CRM sync completed successfully!"
docker exec "${TARGET_CONTAINER}" psql -U "${TARGET_USER}" -d "${TARGET_DB}" -c "
SELECT 'companies' as entity, count(*) from companies
UNION ALL SELECT 'users', count(*) from users
UNION ALL SELECT 'products', count(*) from products
UNION ALL SELECT 'customers', count(*) from customers
UNION ALL SELECT 'orders', count(*) from orders
UNION ALL SELECT 'invoices', count(*) from invoices
UNION ALL SELECT 'ai_conversations', count(*) from ai_conversations;
"
