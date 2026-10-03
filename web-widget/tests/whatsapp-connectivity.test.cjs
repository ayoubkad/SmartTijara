const {test}=require('node:test'),assert=require('node:assert/strict'),load=require('./load-typescript.cjs');
const {connectivityFromProvisioning,getConnectivityLabel}=load('lib/whatsappConnectivity.ts');
for(const [raw,expected]of [['READY','CONNECTED'],['DISCONNECTED_MANUAL','DISCONNECTED_MANUAL'],['DISCONNECTED','DISCONNECTED'],['AWAITING_SCAN','AWAITING_SCAN'],['PROVISIONING','CONNECTING'],['FAILED','ERROR']]) test(`canonical state ${raw} means ${expected}`,()=>assert.equal(connectivityFromProvisioning(raw),expected));
test('manual explanation differs from unexpected warning',()=>{assert.equal(getConnectivityLabel('DISCONNECTED_MANUAL'),'WhatsApp déconnecté par vous');assert.equal(getConnectivityLabel('DISCONNECTED'),'Connexion WhatsApp perdue');});
