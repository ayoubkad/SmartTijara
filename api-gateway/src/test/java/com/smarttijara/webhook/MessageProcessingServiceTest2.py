import re

with open('api-gateway/src/test/java/com/smarttijara/webhook/MessageProcessingServiceTest.java', 'r') as f:
    content = f.read()

# Add mock logic for execute(SessionCallback) to run it
# when(redisTemplate.execute(any(SessionCallback.class))).thenAnswer(invocation -> {
#     SessionCallback callback = invocation.getArgument(0);
#     return callback.execute(redisTemplate);
# });

import_addition = 'import org.springframework.data.redis.core.SessionCallback;\nimport static org.mockito.Mockito.doAnswer;\n'
if 'SessionCallback' not in content:
    content = content.replace('import static org.mockito.Mockito.never;', import_addition + 'import static org.mockito.Mockito.never;')

setup_mock = '''
        when(redisTemplate.execute(any(SessionCallback.class))).thenAnswer(invocation -> {
            SessionCallback<?> callback = invocation.getArgument(0);
            return callback.execute(redisTemplate);
        });
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
'''

content = content.replace('when(redisTemplate.opsForValue()).thenReturn(valueOperations);', setup_mock)

with open('api-gateway/src/test/java/com/smarttijara/webhook/MessageProcessingServiceTest.java', 'w') as f:
    f.write(content)
