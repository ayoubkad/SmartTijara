"""Cheap process readiness: all supervised worker loops must remain alive."""


def worker_is_ready(worker, *, guardian=False):
    tasks = [getattr(worker, "_task", None)]
    if guardian:
        tasks.append(getattr(worker, "_guardian_task", None))
    return bool(getattr(worker, "_running", False)) and all(
        task is not None and not task.done() for task in tasks
    )
