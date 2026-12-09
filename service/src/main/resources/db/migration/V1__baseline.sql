-- Baseline migration: proves Flyway is wired and gives the schema a starting version.
-- The live-service tables (payment_intents, attempts, decisions, status_checks,
-- webhook_events; DESIGN §12) are added in later migrations.
SELECT 1;
