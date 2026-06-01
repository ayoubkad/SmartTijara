import re

with open('ai-service/app/main.py', 'r') as f:
    content = f.read()

# For get_dashboard_overview
old_logic_overview = '''        if whatsapp_qrcode:
            whatsapp_connected = False

        # Build MetricSummary'''
new_logic_overview = '''        if whatsapp_connected:
            whatsapp_qrcode = None
        elif whatsapp_qrcode:
            whatsapp_connected = False

        # Build MetricSummary'''
content = content.replace(old_logic_overview, new_logic_overview)

# For resolve_whatsapp_status
old_logic_resolve = '''    if whatsapp_qrcode:
        whatsapp_connected = False

    return WhatsAppStatusResponse('''
new_logic_resolve = '''    if whatsapp_connected:
        whatsapp_qrcode = None
    elif whatsapp_qrcode:
        whatsapp_connected = False

    return WhatsAppStatusResponse('''
content = content.replace(old_logic_resolve, new_logic_resolve)

with open('ai-service/app/main.py', 'w') as f:
    f.write(content)
