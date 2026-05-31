import re

with open('ai-service/test_chat_worker.py', 'r') as f:
    content = f.read()

# Replace mock_redis.lock.return_value with mock_redis.set
content = content.replace('mock_redis.lock.return_value = mock_redis_lock', 'mock_redis.set = AsyncMock(return_value=True)')

# In test_chat_worker_force_flush_on_max_size
content = content.replace(
    '''        # Assert lock was called with user-scoped key
        mock_redis.lock.assert_called_once_with(
            f"lock:chat:{data['sellerId']}:{data['senderPhone']}", 
            timeout=CHAT_LOCK_TIMEOUT_SECONDS,
            sleep=1.0
        )''',
    '''        # Assert lock was called with user-scoped key
        assert any(call.args[0] == f"lock:chat:{data['sellerId']}:{data['senderPhone']}" for call in mock_redis.set.call_args_list)'''
)

# In test_debounce_task_phase1_burst_confirmed
content = content.replace(
    '''        mock_redis.lock.assert_called_once_with("lock:chat:a75fb482-5acc-4c21-9086-e093666814d1:212658957078", timeout=CHAT_LOCK_TIMEOUT_SECONDS, sleep=1.0)''',
    '''        assert any(call.args[0] == "lock:chat:a75fb482-5acc-4c21-9086-e093666814d1:212658957078" for call in mock_redis.set.call_args_list)'''
)

# In test_debounce_task_phase1_exit
content = content.replace(
    '''        mock_redis.lock.assert_not_called()''',
    '''        assert not any(call.args[0].startswith("lock:chat") for call in mock_redis.set.call_args_list)'''
)

# In test_debounce_task_phase2_flush
content = content.replace(
    '''        mock_redis.lock.assert_called_once_with("lock:chat:a75fb482-5acc-4c21-9086-e093666814d1:212658957078", timeout=CHAT_LOCK_TIMEOUT_SECONDS, sleep=1.0)''',
    '''        assert any(call.args[0] == "lock:chat:a75fb482-5acc-4c21-9086-e093666814d1:212658957078" for call in mock_redis.set.call_args_list)'''
)

# In test_buffer_guardian_flushes_orphans
content = content.replace(
    '''        mock_redis.lock.assert_called_once_with("lock:chat:a75fb482-5acc-4c21-9086-e093666814d1:212658957078", timeout=CHAT_LOCK_TIMEOUT_SECONDS, sleep=1.0)''',
    '''        assert any(call.args[0] == "lock:chat:a75fb482-5acc-4c21-9086-e093666814d1:212658957078" for call in mock_redis.set.call_args_list)'''
)

# In test_run_locked_pipeline_acquires_lock
content = content.replace(
    '''        mock_redis.lock.assert_called_once_with(f"lock:chat:{seller_id}:{user_id}", timeout=CHAT_LOCK_TIMEOUT_SECONDS, sleep=1.0)
        mock_redis_lock.__aenter__.assert_called_once()
        mock_execute_batch.assert_called_once_with(["msg1"], deadline=ANY)
        mock_redis_lock.__aexit__.assert_called_once()''',
    '''        assert any(call.args[0] == f"lock:chat:{seller_id}:{user_id}" for call in mock_redis.set.call_args_list)
        mock_execute_batch.assert_called_once_with(["msg1"], deadline=ANY)'''
)

with open('ai-service/test_chat_worker.py', 'w') as f:
    f.write(content)
