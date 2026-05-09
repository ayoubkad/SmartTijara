-- Pre-initialization for SmartTijara PostgreSQL database
-- This script runs as superuser (postgres) before app migrations.

-- Enable pgvector for vector search
CREATE EXTENSION IF NOT EXISTS vector;

-- Enable pgcrypto for UUID generation (if not already handled)
CREATE EXTENSION IF NOT EXISTS "pgcrypto";
