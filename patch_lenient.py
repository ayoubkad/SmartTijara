import re

with open('api-gateway/src/test/java/com/smarttijara/webhook/MessageProcessingServiceTest.java', 'r') as f:
    content = f.read()

import_statement = "import static org.mockito.Mockito.lenient;\n"
if "import static org.mockito.Mockito.lenient;" not in content:
    content = content.replace("import static org.mockito.Mockito.when;", "import static org.mockito.Mockito.when;\n" + import_statement)

content = content.replace("when(redisTemplate.execute(any(SessionCallback.class)))", "lenient().when(redisTemplate.execute(any(SessionCallback.class)))")

with open('api-gateway/src/test/java/com/smarttijara/webhook/MessageProcessingServiceTest.java', 'w') as f:
    f.write(content)
