import re

with open('web-widget/app/dashboard/customers/page.tsx', 'r') as f:
    content = f.read()

missing_code = '''
  const [activeStatus, setActiveStatus] = useState<ConversationStatusFilter>('ALL');
  const activeStatusRef = useRef(activeStatus);

  useEffect(() => {
    activeStatusRef.current = activeStatus;
  }, [activeStatus]);
'''

content = content.replace(
    '''export default function CustomersPage() {
  const [conversations, setConversations] = useState<ConversationSummary[]>([]);''',
    '''export default function CustomersPage() {
''' + missing_code + '''
  const [conversations, setConversations] = useState<ConversationSummary[]>([]);'''
)

with open('web-widget/app/dashboard/customers/page.tsx', 'w') as f:
    f.write(content)
