import logging
from types import SimpleNamespace
import unittest
from unittest.mock import Mock

from app.private_logging import MetadataOnlyFilter
from app.worker_readiness import worker_is_ready


class WorkerReadinessTests(unittest.TestCase):
    def test_alive_flag_alone_cannot_hide_a_dead_loop_or_guardian(self):
        live = Mock()
        live.done.return_value = False
        dead = Mock()
        dead.done.return_value = True
        worker = SimpleNamespace(_running=True, _task=live, _guardian_task=live)
        self.assertTrue(worker_is_ready(worker, guardian=True))
        worker._guardian_task = dead
        self.assertFalse(worker_is_ready(worker, guardian=True))
        self.assertTrue(worker_is_ready(worker))
        worker._task = dead
        self.assertFalse(worker_is_ready(worker))
        worker._task = None
        self.assertFalse(worker_is_ready(worker))
        worker._task = live
        worker._running = False
        self.assertFalse(worker_is_ready(worker))

    def test_private_logging_drops_unreviewed_fields_and_tracebacks(self):
        private = MetadataOnlyFilter()
        record = logging.LogRecord("test", logging.INFO, "", 1, "synthetic customer content", (), None)
        self.assertFalse(private.filter(record))
        record.safe_ai_trace = True
        self.assertTrue(private.filter(record))
        record.exc_info = (ValueError, ValueError("synthetic private exception"), None)
        self.assertFalse(private.filter(record))


if __name__ == "__main__":
    unittest.main()
