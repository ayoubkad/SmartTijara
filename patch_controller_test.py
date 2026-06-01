import re

with open('api-gateway/src/test/java/com/smarttijara/webhook/EvolutionWebhookControllerTest.java', 'r') as f:
    content = f.read()

mock_addition = '''    @MockBean
    private com.smarttijara.exception.ApiProblemFactory apiProblemFactory;
'''

content = content.replace('    @MockBean\n    private MessageProcessingService', mock_addition + '\n    @MockBean\n    private MessageProcessingService')

with open('api-gateway/src/test/java/com/smarttijara/webhook/EvolutionWebhookControllerTest.java', 'w') as f:
    f.write(content)
