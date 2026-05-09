package com.smarttijara.product;

import java.util.List;

/**
 * Emitted once per CSV bulk import (not per-product) so the AI ingestion
 * listener can call /ingest/batch with all products in a single network round
 * trip and a batched embedding pass. This avoids the historical fan-out where
 * a 2000-row CSV produced 2000 individual events on the ingestionExecutor.
 *
 * Field copies (not JPA entities) keep async listeners safe from
 * LazyInitializationException.
 */
public record ProductBulkIngestRequestedEvent(
        List<ProductCreatedEvent> items
) {
}
