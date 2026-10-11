"""Staging emits only reviewed metadata traces, never legacy customer diagnostics."""
import logging


class MetadataOnlyFilter(logging.Filter):
    def filter(self, record):
        return bool(getattr(record, "safe_ai_trace", False)) and not record.exc_info


def enable_private_logging():
    for handler in logging.getLogger().handlers:
        handler.addFilter(MetadataOnlyFilter())
