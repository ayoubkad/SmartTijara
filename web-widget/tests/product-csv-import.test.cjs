const { test } = require('node:test');
const assert = require('node:assert/strict');
const React = require('react');
const { act, create } = require('react-test-renderer');
const { File } = require('node:buffer');
const load = require('./load-typescript.cjs');

const fields = ['name', 'price', 'stock', 'category', 'description'];
const canonicalMappings = { name: 0, description: 1, price: 2, category: 3, stock: 4 };
const rowError = { rowNumber: 3, field: 'price', code: 'INVALID_PRICE', message: 'Prix invalide.' };
function analysis(overrides = {}) {
  return {
    status: 'READY_TO_IMPORT', code: 'CSV_READY', message: 'Fichier prêt.',
    headers: ['name', 'description', 'price', 'category', 'stock'].map((original, index) => ({ index, original, normalized: original })),
    detectedMappings: Object.fromEntries(Object.entries(canonicalMappings).map(([field, sourceIndex]) => [field, { sourceIndex, confidence: 1, requiresConfirmation: false, candidates: [sourceIndex] }])),
    mappings: canonicalMappings, requiredFields: ['name', 'price', 'stock'], missingFields: [],
    officialTemplate: true, requiresConfirmation: false, canImport: true,
    encoding: 'UTF-8', bom: false, delimiter: ',', rowCount: 1, validRows: 1, invalidRows: 0,
    preview: [{ rowNumber: 2, name: 'Produit CSV', description: '', price: '1200.50', stock: '0', category: 'General', valid: true, errors: [] }],
    rowErrors: [], warnings: [], limits: { maxFileSizeBytes: 10485760, maxRows: 10000, maxColumns: 100, previewRows: 10, errorDetails: 100, previewCellCharacters: 500, maxHeaderCharacters: 1000 },
    ...overrides,
  };
}
const result = (overrides = {}) => ({ status: 'SUCCESS', code: 'CSV_IMPORTED', message: 'Importé.', importedCount: 1, rowCount: 1, invalidRows: 0, rowErrors: [], warnings: [], ...overrides });
const text = node => Array.isArray(node) ? node.map(text).join('') : typeof node === 'string' || typeof node === 'number' ? String(node) : (node?.children ?? []).map(text).join('');
const deferred = () => { let resolve, reject; const promise = new Promise((yes, no) => { resolve = yes; reject = no; }); return { promise, resolve, reject }; };
const fixtureFile = name => new File(['name,price,stock\nProduit CSV,1200.50,0\n'], name || 'catalogue.csv', { type: 'text/csv' });

function helpers(boundary = {}) {
  return load('lib/productImport.ts', { './api': { longRunningApi: boundary } }, { Blob, FormData, URL });
}

function mount({ analyze = async () => analysis(), execute = async () => result(), refresh = async () => {}, download = async () => new Blob(['headers']) } = {}) {
  let session = { generation: 1, sellerId: 'seller-one', token: 'token-one' };
  const calls = { analyze: [], execute: [], downloaded: [], close: 0, refresh: 0 };
  const pure = helpers();
  const component = load('app/dashboard/products/components/ProductCsvImportDialog.tsx', {
    '@/components/ui/commerce': load('components/ui/commerce.tsx'),
    '@/hooks/useDialogFocus': { useDialogFocus() {} },
    '@/hooks/useAuthSession': { useAuthSession: () => session },
    '@/lib/api': { authStorage: { getSessionSnapshot: () => ({ ...session }), isCurrentSession: original => original.generation === session.generation && original.sellerId === session.sellerId } },
    '@/lib/productImport': {
      ...pure,
      analyzeProductCsv: (...args) => { calls.analyze.push(args); return analyze(...args); },
      executeProductCsvImport: (...args) => { calls.execute.push(args); return execute(...args); },
      downloadProductCsvTemplate: download,
      downloadCsvBlob: (...args) => calls.downloaded.push(args),
    },
  }, { window: new EventTarget(), AbortController }).ProductCsvImportDialog;
  const props = { onClose: () => calls.close++, onImported: () => { calls.refresh++; return refresh(); } };
  let view;
  act(() => { view = create(React.createElement(component, props)); });
  const button = label => view.root.findAllByType('button').find(node => text(node.props.children).trim() === label);
  const input = () => view.root.findByProps({ id: 'products-csv' });
  return {
    calls, view, button, input,
    text: () => text(view.toJSON()),
    choose: async file => { await act(async () => { input().props.onChange({ target: { files: [file], value: 'selected' } }); }); },
    click: async label => { await act(async () => { button(label).props.onClick(); }); },
    map: (field, value) => act(() => { view.root.findByProps({ id: `csv-column-${field}` }).props.onChange({ target: { value: String(value) } }); }),
    switchSession: () => act(() => { session = { generation: 2, sellerId: 'seller-two', token: 'token-two' }; view.update(React.createElement(component, props)); }),
    changeCredentialsWithoutRender: () => { session = { generation: 2, sellerId: 'seller-two', token: 'token-two' }; },
    stop: () => act(() => view.unmount()),
  };
}

test('official template goes directly to preview; import requires an explicit click and refreshes products', async () => {
  const h = mount();
  try {
    await h.choose(fixtureFile());
    assert.ok(h.text().includes('Aperçu des produits'));
    assert.ok(h.text().includes('Modèle SmartTijara reconnu'));
    assert.ok(h.text().includes("Les colonnes sont prêtes pour l'import."));
    assert.equal(h.view.root.findAllByType('select').length, 0);
    assert.equal(h.calls.execute.length, 0);
    assert.equal(h.button('Importer un produit').props.disabled, false);
    await h.click('Importer un produit');
    assert.equal(h.calls.execute.length, 1);
    assert.deepEqual(h.calls.execute[0][1], canonicalMappings);
    assert.equal(h.calls.refresh, 1);
    assert.ok(h.text().includes('Un produit importé avec succès.'));
    assert.equal(h.calls.close, 0, 'No timer closes the reviewable result');
    assert.ok(h.button('Choisir un autre fichier'));
    assert.ok(h.button('Télécharger le modèle CSV'));
  } finally { h.stop(); }
});

test('compatible foreign aliases go directly to preview with optional mapping changes and explicit import', async () => {
  const mappings = { name: 0, price: 1, stock: 2, category: 3 };
  const foreign = analysis({ officialTemplate: false, mappings,
    headers: ['product_name', 'prix', 'quantite', 'categorie'].map((original, index) => ({ index, original, normalized: original })),
  });
  const h = mount({ analyze: async () => foreign });
  try {
    await h.choose(fixtureFile('étranger.csv'));
    assert.equal(h.view.root.findAllByType('select').length, 0);
    assert.ok(h.text().includes('Format compatible détecté'));
    assert.ok(h.text().includes('SmartTijara a reconnu automatiquement les colonnes nécessaires.'));
    assert.ok(!h.text().includes('format différent'));
    assert.ok(h.text().includes('Aperçu des produits'));
    assert.equal(h.calls.execute.length, 0);
    await h.click('Modifier les colonnes');
    assert.equal(h.view.root.findByProps({ id: 'csv-column-name' }).props.value, '0');
    assert.equal(h.view.root.findByProps({ id: 'csv-column-price' }).props.value, '1');
    assert.ok(!h.text().includes('Vérification requise'));
    await h.click('Vérifier les colonnes');
    assert.deepEqual(h.calls.analyze[1][1], mappings);
    assert.ok(h.text().includes('Aperçu des produits'));
    await h.click('Importer un produit');
    assert.deepEqual(h.calls.execute[0][1], mappings);
  } finally { h.stop(); }
});

test('preview keeps the original product fields on desktop and mobile and shows invalid rows without update actions', async () => {
  const first = analysis().preview[0];
  const rows = [first, { ...first, rowNumber: 3, name: 'Deuxième produit' },
    { ...first, rowNumber: 4, name: 'Ligne invalide', valid: false, errors: [rowError] }];
  const h = mount({ analyze: async () => analysis({ preview: rows, rowCount: 3, validRows: 2, invalidRows: 1, rowErrors: [rowError] }),
    execute: async () => result({ status: 'PARTIAL_SUCCESS', importedCount: 2, rowCount: 3, invalidRows: 1, rowErrors: [rowError] }) });
  try {
    await h.choose(fixtureFile());
    const table = h.view.root.findByType('table');
    const cards = h.view.root.findByProps({ 'aria-label': 'Aperçu des produits' });
    for (const surface of [table, cards]) {
      assert.ok(text(surface).includes('Deuxième produit'));
      assert.ok(text(surface).includes(new Intl.NumberFormat('fr-MA', { style: 'currency', currency: 'MAD', maximumFractionDigits: 2 }).format('1200.50')));
      assert.ok(text(surface).includes('À corriger'));
      assert.ok(!text(surface).includes('SKU'));
      assert.ok(!text(surface).includes('Mettre à jour'));
    }
    assert.deepEqual(table.findAllByType('th').map(text), ['Produit', 'Prix', 'Stock', 'Catégorie']);
    assert.ok(h.text().includes('Lignes valides : 2'));
    assert.ok(h.text().includes('À corriger : 1'));
    await h.click('Importer 2 produits');
    assert.ok(h.text().includes('2 produits importés.'));
    assert.ok(h.text().includes('Une ligne n’a pas pu être importée.'));
    assert.equal(h.calls.refresh, 1);
  } finally { h.stop(); }
});

test('zero or malformed imported count cannot become a success', () => {
  const api = helpers();
  assert.equal(api.productCsvResultPhase(result()), 'SUCCESS');
  assert.equal(api.productCsvResultPhase(result({ invalidRows: 1 })), 'PARTIAL_SUCCESS');
  assert.equal(api.productCsvResultPhase(result({ importedCount: 1.5 })), 'ERROR');
  assert.equal(api.productCsvResultPhase(result({ importedCount: -1 })), 'ERROR');
  assert.equal(api.productCsvResultPhase(result({ importedCount: 0 })), 'ERROR');
});

test('malformed nonzero result remains uncertain instead of claiming no persistence', async () => {
  const h = mount({ execute: async () => result({ importedCount: 1.5 }) });
  try {
    await h.choose(fixtureFile());
    await h.click('Importer un produit');
    assert.ok(h.text().includes('Impossible de confirmer le résultat.'));
    assert.ok(!h.text().includes('Aucun produit n’a été importé.'));
    assert.equal(h.calls.refresh, 0);
  } finally { h.stop(); }
});

test('cost/sale ambiguity stays unselected until merchant chooses selling price', async () => {
  const ambiguous = analysis({ status: 'MAPPING_REQUIRED', code: 'CSV_MAPPING_REQUIRED', officialTemplate: false, requiresConfirmation: true, canImport: false,
    mappings: { name: 0, stock: 3 }, missingFields: ['price'],
    headers: ['produit', 'prix_achat', 'prix_vente', 'stock'].map((original, index) => ({ index, original, normalized: original })),
    detectedMappings: { name: { sourceIndex: 0, confidence: 0.95, requiresConfirmation: false, candidates: [0] }, stock: { sourceIndex: 3, confidence: 1, requiresConfirmation: false, candidates: [3] }, price: { sourceIndex: null, confidence: 0, requiresConfirmation: true, candidates: [1, 2] } },
  });
  const h = mount({ analyze: async (_file, mappings) => mappings ? analysis({ officialTemplate: false, mappings }) : ambiguous });
  try {
    await h.choose(fixtureFile());
    assert.equal(h.view.root.findByProps({ id: 'csv-column-price' }).props.value, '');
    assert.ok(h.text().includes('Vérification requise'));
    assert.ok(h.text().includes("Certaines colonnes doivent être confirmées avant l'import."));
    assert.ok(h.text().includes('À confirmer : plusieurs colonnes possibles.'));
    await h.click('Vérifier les colonnes');
    assert.equal(h.calls.analyze.length, 1);
    assert.ok(h.text().includes('Choisissez une colonne pour : Prix de vente.'));
    h.map('price', 2);
    await h.click('Vérifier les colonnes');
    assert.equal(h.calls.analyze[1][1].price, 2);
    assert.ok(h.text().includes('Aperçu des produits'));
    assert.equal(h.calls.execute.length, 0);
  } finally { h.stop(); }
});

test('unrecognized headers allow configuration; missing or reused columns never execute', async () => {
  const unknown = analysis({ status: 'MAPPING_REQUIRED', officialTemplate: false, requiresConfirmation: true, canImport: false,
    mappings: {}, detectedMappings: {}, missingFields: ['name', 'price', 'stock'],
    headers: ['alpha', 'beta', 'gamma'].map((original, index) => ({ index, original, normalized: original })),
  });
  const h = mount({ analyze: async () => unknown });
  try {
    await h.choose(fixtureFile());
    assert.ok(h.text().includes('Vérification requise'));
    assert.equal(h.view.root.findAllByType('select').length, fields.length);
    h.map('name', 0); h.map('price', 0); h.map('stock', 2);
    await h.click('Vérifier les colonnes');
    assert.ok(h.text().includes('Chaque champ doit utiliser une colonne différente.'));
    assert.equal(h.calls.analyze.length, 1);
    assert.equal(h.calls.execute.length, 0);
  } finally { h.stop(); }
});

test('empty and oversized files never reach analyze or import; template remains available', async () => {
  const h = mount();
  try {
    await h.choose(new File([], 'vide.csv'));
    assert.ok(h.text().includes('Le fichier CSV est vide.'));
    assert.ok(h.button('Télécharger le modèle CSV'));
    assert.ok(h.button('Choisir un autre fichier'));
    await h.choose({ name: 'trop-grand.csv', size: 10485761 });
    assert.ok(h.text().includes('dépasse la limite de 10 Mo'));
    assert.equal(h.calls.analyze.length, 0);
    assert.equal(h.calls.execute.length, 0);
    await h.click('Télécharger le modèle CSV');
    assert.equal(h.calls.downloaded.length, 1);
  } finally { h.stop(); }
});

for (const [code, message, overrides] of [
  ['CSV_NO_DATA_ROWS', 'Le fichier utilise un format valide, mais aucun produit n’a été trouvé.', { rowCount: 0, preview: [] }],
  ['CSV_NO_VALID_ROWS', "Aucun produit valide n'a été trouvé.", { rowCount: 1, invalidRows: 1, rowErrors: [rowError] }],
  ['CSV_INVALID_FORMAT', 'Le fichier CSV est mal formé.', { headers: [], preview: [] }],
]) test(`${code}: no success and no enabled import action`, async () => {
  const h = mount({ analyze: async () => analysis({ status: 'ERROR', code, message, validRows: 0, canImport: false, ...overrides }) });
  try {
    await h.choose(fixtureFile());
    assert.ok(h.text().includes(message));
    assert.ok(!h.text().includes('avec succès'));
    assert.equal(h.button('Importer').props.disabled, true);
    assert.equal(h.calls.execute.length, 0);
  } finally { h.stop(); }
});

test('partial validation/import counts and row errors remain visible; refresh failure never erases persistence success', async () => {
  const h = mount({
    analyze: async () => analysis({ rowCount: 2, validRows: 1, invalidRows: 1, rowErrors: [rowError] }),
    execute: async () => result({ status: 'PARTIAL_SUCCESS', rowCount: 2, invalidRows: 1, rowErrors: [rowError] }),
    refresh: async () => { throw new Error('Refetch failed'); },
  });
  try {
    await h.choose(fixtureFile());
    assert.ok(h.text().includes('Seule la ligne valide sera importée.'));
    await h.click('Importer un produit');
    assert.ok(h.text().includes('Un produit importé.'));
    assert.ok(h.text().includes('Une ligne n’a pas pu être importée.'));
    assert.ok(h.text().includes('Ligne 3 — Le prix doit être un nombre avec au maximum deux décimales'));
    assert.ok(!h.text().includes(rowError.message));
    assert.ok(h.text().includes('Les produits sont importés. Actualisez le catalogue'));
    assert.ok(!h.text().includes('Aucun produit n’a été importé'));
  } finally { h.stop(); }
});

test('a zero count response is an error and never refreshes or displays success', async () => {
  const h = mount({ execute: async () => result({ importedCount: 0 }) });
  try {
    await h.choose(fixtureFile());
    await h.click('Importer un produit');
    assert.ok(h.text().includes('Aucun produit n’a été importé.'));
    assert.ok(!h.text().includes('avec succès'));
    assert.equal(h.calls.refresh, 0);
    assert.equal(h.button('Importer').props.disabled, true);
  } finally { h.stop(); }
});

test('successful persistence permits immediate closing while catalog refresh is still pending', async () => {
  const refresh = deferred();
  const h = mount({ refresh: () => refresh.promise });
  try {
    await h.choose(fixtureFile());
    await h.click('Importer un produit');
    assert.equal(h.calls.refresh, 1);
    assert.ok(h.text().includes('Un produit importé avec succès.'));
    await h.click('Fermer');
    assert.equal(h.calls.close, 1);
    await act(async () => refresh.resolve());
    assert.equal(h.calls.execute.length, 1);
  } finally { h.stop(); }
});

test('synchronous double clicks only submit once and guard closing/replacing while execution is in flight', async () => {
  const pending = deferred();
  const h = mount({ execute: () => pending.promise });
  try {
    await h.choose(fixtureFile());
    const importButton = h.button('Importer un produit');
    act(() => { importButton.props.onClick(); importButton.props.onClick(); });
    assert.equal(h.calls.execute.length, 1);
    assert.equal(h.button('Choisir un autre fichier').props.disabled, true);
    act(() => h.button('Annuler').props.onClick());
    assert.equal(h.calls.close, 0);
    await act(async () => pending.resolve(result()));
    assert.ok(h.text().includes('Un produit importé avec succès.'));
  } finally { h.stop(); }
});

test('replacing a file aborts the former analysis and ignores its late result', async () => {
  const former = deferred();
  const h = mount({ analyze: file => file.name === 'ancien.csv' ? former.promise : Promise.resolve(analysis()) });
  try {
    await h.choose(fixtureFile('ancien.csv'));
    await h.choose(fixtureFile('nouveau.csv'));
    assert.equal(h.calls.analyze[0][2].aborted, true);
    await act(async () => former.resolve(analysis({ message: 'ANCIEN_RESULTAT', preview: [{ ...analysis().preview[0], name: 'Produit ancien' }] })));
    assert.ok(h.text().includes('nouveau.csv'));
    assert.ok(!h.text().includes('Produit ancien'));
    await h.click('Importer un produit');
    assert.equal(h.calls.execute[0][0].name, 'nouveau.csv');
  } finally { h.stop(); }
});

test('session change aborts pending execution and old result cannot show data or refresh new seller', async () => {
  const pending = deferred();
  const h = mount({ execute: () => pending.promise });
  try {
    await h.choose(fixtureFile('catalogue-vendeur-one.csv'));
    await h.click('Importer un produit');
    h.switchSession();
    assert.equal(h.calls.execute[0][2].aborted, true);
    await act(async () => pending.resolve(result()));
    assert.ok(!h.text().includes('catalogue-vendeur-one'));
    assert.ok(!h.text().includes('avec succès'));
    assert.equal(h.calls.refresh, 0);
  } finally { h.stop(); }
});

test('old ready file cannot be submitted under new credentials before React has reset the dialog', async () => {
  const h = mount();
  try {
    await h.choose(fixtureFile('ancien-vendeur.csv'));
    h.changeCredentialsWithoutRender();
    await h.click('Importer un produit');
    assert.equal(h.calls.execute.length, 0);
    assert.equal(h.calls.refresh, 0);
  } finally { h.stop(); }
});

test('a transport timeout keeps the commit result uncertain and does not promise zero products', async () => {
  const h = mount({ execute: async () => { throw new Error('Network timeout'); } });
  try {
    await h.choose(fixtureFile());
    await h.click('Importer un produit');
    assert.ok(h.text().includes('Impossible de confirmer le résultat. Vérifiez le catalogue avant de réessayer avec le même fichier.'));
    assert.ok(!h.text().includes('Aucun produit n’a été importé.'));
    assert.ok(!h.text().includes('avec succès'));
    assert.equal(h.calls.execute.length, 1);
  } finally { h.stop(); }
});

test('duplicate receipt is shown as failure with recovery actions and no automatic POST retry', async () => {
  const h = mount({ execute: async () => { throw { response: { status: 409, data: result({ status: 'ERROR', code: 'CSV_ALREADY_IMPORTED', importedCount: 0, message: 'Ce fichier a déjà été importé. Aucun nouveau produit n’a été créé.' }) } }; } });
  try {
    await h.choose(fixtureFile());
    await h.click('Importer un produit');
    assert.ok(h.text().includes('Ce fichier a déjà été importé.'));
    assert.equal(h.calls.execute.length, 1);
    assert.equal(h.calls.refresh, 0);
    assert.ok(h.button('Choisir un autre fichier'));
    assert.ok(h.button('Télécharger le modèle CSV'));
    assert.ok(!h.text().includes('avec succès'));
  } finally { h.stop(); }
});

test('multipart API sends original file plus confirmed index mapping and downloads actual backend template', async () => {
  const calls = [];
  const template = new Blob(['name,description,price,category,stock\n'], { type: 'text/csv;charset=utf-8' });
  const api = helpers({ post: async (...args) => { calls.push(args); return { data: args[0].endsWith('analyze') ? analysis() : result() }; }, get: async (...args) => { calls.push(args); return { data: template }; } });
  const file = fixtureFile();
  const signal = new AbortController().signal;
  await api.analyzeProductCsv(file, undefined, signal);
  await api.analyzeProductCsv(file, canonicalMappings, signal);
  await api.executeProductCsvImport(file, canonicalMappings, signal);
  assert.equal(calls[0][1].get('options'), null);
  assert.deepEqual(JSON.parse(await calls[1][1].get('options').text()), { mappings: canonicalMappings });
  assert.deepEqual(JSON.parse(await calls[2][1].get('options').text()), { mappings: canonicalMappings });
  assert.equal(calls[2][1].get('file').name, file.name);
  assert.equal(calls[2][2].signal, signal);
  const downloaded = await api.downloadProductCsvTemplate(signal);
  assert.equal(downloaded, template);
  assert.equal(calls[3][0], '/api/products/import/template');
});

test('export keeps five catalog fields, quotes special characters and protects formulas without internal UUID or SKU', () => {
  const api = helpers();
  const csv = api.buildProductsExportCsv([
    { id: 'internal-id-one', name: 'Produit "édition", neuf\nعربي', price: 1200.5, stockQuantity: 0, category: 'Photo, Vidéo', description: 'Description\n"complète"' },
    { id: 'internal-id-two', name: '=SUM(1,2)', price: 1, stockQuantity: 2, category: '@SUM(A1)', description: '+FORMULE' },
    { id: 'internal-id-three', name: 'Troisième produit', price: 0, stockQuantity: 0 },
  ]);
  assert.ok(csv.startsWith('Name,Price,Stock Quantity,Category,Description\n'));
  assert.ok(csv.includes('"Produit ""édition"", neuf\nعربي"'));
  assert.ok(csv.includes('"1200.5","0","Photo, Vidéo"'));
  assert.ok(csv.includes('"\'=SUM(1,2)"'));
  assert.ok(csv.includes('"\'@SUM(A1)"'));
  assert.ok(csv.includes('"Description\n""complète"""'));
  assert.ok(csv.includes('"\'+FORMULE"'));
  assert.ok(csv.includes('"Troisième produit","0","0","General",""'));
  assert.equal(csv.includes('internal-id'), false);
  assert.equal(csv.includes('SKU'), false);
  assert.equal(csv.includes('sellerId'), false);
});
