// Real isolated gateway/PostgreSQL/Redis and native Chrome. No catalogue API is mocked.
// Start RealtimeAuditHarnessTest explicitly and pass its private fixture path.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { chromium } = require('playwright');
const auditRendered = require('./commerce-accessibility.cjs');

const fixture = JSON.parse(fs.readFileSync(process.argv[2], 'utf8'));
const frontend = process.env.FRONTEND_URL || 'http://localhost:3300';
const output = process.env.PRODUCT_IMPORT_OUTPUT || path.resolve(__dirname, '../../docs/validation/smart-csv');
const checks = [], views = [], responses = [], pageErrors = [];
const run = Date.now().toString(36);
fs.mkdirSync(output, { recursive: true });
const runtimePath = path.resolve(__dirname, '../../.agents/skills/frontend-design-codex/.shared/visual-runtime/scripts/visual_lint.mjs');
const runtimeBody = fs.readFileSync(runtimePath, 'utf8').split('const domFindings = await page.evaluate(() => {')[1].split('\n    });')[0];
const dialogRuntimeLint = new Function(runtimeBody.replace("document.querySelectorAll('body *')", "document.querySelectorAll('[role=dialog] *')"));
const publish = (result, error) => fs.writeFileSync(path.join(output, 'browser-results.json'), JSON.stringify({
  result, scope: 'Production Next.js UI; native Chrome, real isolated gateway, PostgreSQL and Redis; fake Evolution provider. AI indexing is verified separately. No import responses mocked.',
  checks, views, responses, pageErrors, ...(error ? { error } : {}),
}, null, 2));
const pass = (scenario, extra = {}) => { checks.push({ scenario, result: 'PASS', ...extra }); publish('IN_PROGRESS'); console.log(`${scenario}: PASS`); };

(async () => {
  const browser = await chromium.launch({ headless: true,
    executablePath: process.env.CHROME_PATH || '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome' });
  const context = await browser.newContext({ viewport: { width: 1440, height: 900 }, reducedMotion: 'reduce', acceptDownloads: true });
  // Configure the harness CORS origin to match FRONTEND_URL; requests use native transport.
  const page = await context.newPage();
  page.on('pageerror', error => pageErrors.push(error.name));
  page.on('response', response => {
    const pathname = new URL(response.url()).pathname;
    if (pathname.includes('/api/products')) responses.push({ pathname, method: response.request().method(), status: response.status() });
  });
  const dialog = page.getByRole('dialog', { name: 'Importation groupée' });
  const executionCount = () => responses.filter(r => r.pathname === '/api/products/bulk-import' && r.method === 'POST').length;
  const waitAnalysis = () => page.waitForResponse(r => new URL(r.url()).pathname === '/api/products/import/analyze' && r.request().method() === 'POST');
  const waitImport = () => page.waitForResponse(r => new URL(r.url()).pathname === '/api/products/bulk-import' && r.request().method() === 'POST');

  async function login(seller, alreadyOnLogin = false) {
    if (!alreadyOnLogin) await page.goto(`${frontend}/auth/login`);
    await page.getByLabel('Adresse e-mail').fill(seller.email);
    await page.getByLabel('Mot de passe', { exact: true }).fill(seller.password);
    const response = page.waitForResponse(r => new URL(r.url()).pathname === '/api/auth/login' && r.request().method() === 'POST');
    await page.getByRole('button', { name: 'Se connecter', exact: true }).click();
    assert.equal((await response).status(), 200);
    await page.waitForURL('**/dashboard**');
    if (new URL(page.url()).pathname !== '/dashboard/products') {
      await page.getByRole('navigation', { name: 'Navigation principale', exact: true }).getByRole('link', { name: 'Produits', exact: true }).click();
    }
    await page.getByRole('button', { name: 'Import groupé', exact: true }).waitFor();
  }
  async function open() {
    if (await dialog.isVisible()) await dialog.getByRole('button', { name: /Fermer/ }).last().click();
    await page.getByRole('button', { name: 'Import groupé', exact: true }).click();
    await dialog.waitFor();
  }
  async function upload(content, name = 'catalogue.csv') {
    const response = waitAnalysis();
    await dialog.locator('input[type=file]').setInputFiles({ name, mimeType: 'text/csv', buffer: Buffer.from(content, 'utf8') });
    const result = await response;
    assert.equal(result.status(), 200);
    return result.json();
  }
  async function confirmMapping() {
    const response = waitAnalysis();
    await dialog.getByRole('button', { name: /Vérifier les colonnes/ }).click();
    return (await response).json();
  }
  async function execute(expectedStatus = 200, spam = false) {
    const button = dialog.getByRole('button', { name: /^Importer (?:\d+|un|deux) produit/ });
    await button.waitFor();
    await page.waitForFunction(() => [...document.querySelectorAll('[role=dialog] button')].some(b => /^Importer (?:\d+|un|deux) produit/.test(b.textContent.trim()) && !b.disabled));
    const before = executionCount();
    const response = waitImport();
    if (spam) await button.evaluate(b => { b.click(); b.click(); b.click(); });
    else await button.click();
    const result = await response;
    assert.equal(result.status(), expectedStatus);
    const body = await result.json();
    assert.equal(executionCount() - before, 1);
    return body;
  }
  async function assertProduct(name, expectedPrice) {
    const response = await page.request.get(`${fixture.apiUrl}/api/products?size=100`, { headers: { Authorization: `Bearer ${fixture.seller1.token}` } });
    assert.equal(response.status(), 200);
    const products = (await response.json()).content;
    const matches = products.filter(p => p.name === name);
    assert.equal(matches.length, 1, 'Exactly one persisted product');
    if (expectedPrice !== undefined) assert.equal(Number(matches[0].price), expectedPrice);
    assert.equal(matches[0].sellerId, fixture.seller1.id);
    return matches[0];
  }
  async function capture(width, name, surface = dialog) {
    await page.setViewportSize({ width, height: 900 });
    await surface.waitFor();
    const layout = await surface.evaluate(element => ({
      overflow: document.documentElement.scrollWidth > innerWidth + 1 || element.scrollWidth > element.clientWidth + 1,
      smallControls: [...element.querySelectorAll('button,select,summary,input:not([type=file])')].filter(e => {
        const rect = e.getBoundingClientRect();
        return rect.width > 0 && rect.height > 0 && (rect.height < 44 || rect.width < 44);
      }).map(e => ({ tag: e.tagName, label: e.getAttribute('aria-label') || e.textContent.trim(), height: e.getBoundingClientRect().height })),
    }));
    assert.equal(layout.overflow, false, `${width}px horizontal overflow`);
    assert.deepEqual(layout.smallControls, [], `${width}px touch targets`);
    const commerce = await page.evaluate(auditRendered, '[role=dialog] *');
    assert.deepEqual(commerce, [], `${width}px contrast/type audit`);
    const rawRuntime = await page.evaluate(dialogRuntimeLint);
    const screenshot = `${name}-${width}.png`;
    await page.screenshot({ path: path.join(output, screenshot), fullPage: true });
    views.push({ width, screenshot, layout, commerce, rawRuntime });
    publish('IN_PROGRESS');
  }
  try {
    await login(fixture.seller1);
    await open();
    const download = page.waitForEvent('download');
    await dialog.getByRole('button', { name: /Télécharger le modèle CSV/i }).click();
    const templatePath = path.join(output, 'downloaded-template.csv');
    await (await download).saveAs(templatePath);
    const header = fs.readFileSync(templatePath, 'utf8').trim().split(/\r?\n/)[0];
    assert.equal(header.replace(/^\uFEFF/, ''), 'name,description,price,category,stock');
    const officialName = `Modèle officiel ${run}`;
    const officialCsv = `${header}\n${officialName},Produit de test,1200.50,Maison,0\n`;
    let analysis = await upload(officialCsv, 'modele-rempli.csv');
    assert.equal(analysis.officialTemplate, true);
    assert.equal(analysis.canImport, true);
    assert.equal(analysis.validRows, 1);
    assert.equal(Object.hasOwn(analysis, 'createdCount'), false);
    assert.equal(Object.hasOwn(analysis.preview[0], 'sku'), false);
    assert.doesNotMatch(await dialog.innerText(), /SKU|Référence|mettre à jour/i);
    assert.equal(executionCount(), 0, 'Analysis/preview never persists');
    assert.equal(await dialog.locator('select').count(), 0, 'Official template skips mapping');
    await dialog.getByText(officialName, { exact: true }).filter({ visible: true }).first().waitFor();
    await capture(1440, 'official-preview');
    let result = await execute(200, true);
    assert.equal(result.importedCount, 1);
    await assertProduct(officialName, 1200.5);
    await dialog.getByRole('button', { name: /Fermer/ }).last().click();
    await page.getByText(officialName, { exact: true }).filter({ visible: true }).first().waitFor();
    pass('Official template download → populate one row → preview → real import → catalogue; stock 0 and double-click guard');

    await open();
    const foreignName = `Été متجر ${run}`;
    analysis = await upload(`\uFEFFproduct_name;prix;quantite;categorie\n${foreignName};12.50;3;Décoration\n`, 'catalogue-externe.csv');
    assert.equal(analysis.bom, true);
    assert.equal(analysis.delimiter, ';');
    assert.deepEqual(analysis.mappings, { name: 0, price: 1, stock: 2, category: 3 });
    assert.equal(await dialog.locator('select').count(), 0, 'Compatible aliases skip mandatory mapping');
    await dialog.getByText('Format compatible détecté', { exact: true }).waitFor();
    for (const width of [1280, 1024, 390]) await capture(width, 'foreign-compatible');
    await dialog.getByRole('button', { name: 'Modifier les colonnes', exact: true }).click();
    analysis = await confirmMapping();
    assert.equal(analysis.canImport, true);
    await capture(390, 'foreign-preview');
    result = await execute();
    assert.equal(result.importedCount, 1);
    await assertProduct(foreignName, 12.5);
    pass('Foreign French/English aliases, UTF-8 BOM, semicolon and Arabic/accented text; direct compatible preview and optional mapping; mobile 390px');

    await page.setViewportSize({ width: 1440, height: 900 });
    await open();
    const ambiguousName = `Prix confirmé ${run}`;
    analysis = await upload(`produit,prix_achat,prix_vente,stock\n${ambiguousName},40,75,2\n`, 'prix-ambigus.csv');
    assert.equal(analysis.requiresConfirmation, true);
    assert.equal(analysis.mappings.price, undefined);
    assert.equal(analysis.canImport, false);
    await dialog.getByLabel(/^Prix/).selectOption('2');
    analysis = await confirmMapping();
    assert.equal(analysis.canImport, true);
    await capture(1440, 'confirmed-price-preview');
    await execute();
    await assertProduct(ambiguousName, 75);
    pass('Purchase/sale price ambiguity never guessed; selected sale price persisted');

    await open();
    const unknownName = `Colonnes personnalisées ${run}`;
    analysis = await upload(`désignation boutique\tmontant catalogue\tunités vendables\n${unknownName}\t25.50\t4\n`, 'colonnes-personnalisees.csv');
    assert.equal(analysis.delimiter, '\t');
    assert.equal(analysis.canImport, false);
    assert.equal(analysis.missingFields.length, 3);
    await dialog.locator('#csv-column-name').selectOption('0');
    await dialog.locator('#csv-column-price').selectOption('1');
    await dialog.locator('#csv-column-stock').selectOption('2');
    analysis = await confirmMapping();
    assert.equal(analysis.validRows, 1);
    await execute();
    await assertProduct(unknownName, 25.5);
    pass('Unknown headers are manually mapped, previewed and imported; tab delimiter supported');

    await open();
    analysis = await upload('name,price,stock\nProduit invalide,-2,nope\n', 'invalide.csv');
    assert.equal(analysis.code, 'CSV_NO_VALID_ROWS');
    assert.equal(analysis.canImport, false);
    const beforeInvalid = executionCount();
    assert.equal(await dialog.getByRole('button', { name: /^Importer (?:\d+|un|deux) produit/ }).count(), 0);
    assert.doesNotMatch(await dialog.innerText(), /Successfully imported 0|0 produits? importés?/i);
    await capture(390, 'invalid-file');
    assert.equal(executionCount(), beforeInvalid);
    analysis = await upload('name,description,price,category,stock\n', 'entetes-seules.csv');
    assert.equal(analysis.code, 'CSV_NO_DATA_ROWS');
    analysis = await upload('   \n \t\n', 'vide.csv');
    assert.equal(analysis.code, 'CSV_EMPTY');
    assert.equal(await dialog.getByRole('button', { name: /Télécharger le modèle CSV/i }).isVisible(), true);
    pass('Invalid, header-only and whitespace files never show zero-product success; errors retained and replacement/template available');

    await page.setViewportSize({ width: 1440, height: 900 });
    analysis = await upload(`${header}\nPartiel ${run},Bon,15,Maison,1\nErreur ${run},Mauvais,-5,Maison,2\n`, 'partiel.csv');
    assert.equal(analysis.validRows, 1);
    assert.equal(analysis.invalidRows, 1);
    result = await execute();
    assert.equal(result.status, 'PARTIAL_SUCCESS');
    assert.equal(result.importedCount, 1);
    assert.equal(result.invalidRows, 1);
    await assertProduct(`Partiel ${run}`, 15);
    pass('Partial import persists only valid rows and returns the rejected-row summary');

    await open();
    await upload(officialCsv, 'modele-rempli.csv');
    result = await execute(409);
    assert.equal(result.code, 'CSV_ALREADY_IMPORTED');
    await assertProduct(officialName, 1200.5);
    pass('Re-upload of the same file returns a clear conflict without creating another product');

    await dialog.getByRole('button', { name: /Fermer/ }).last().click();
    await page.getByRole('button', { name: 'Déconnexion', exact: true }).filter({ visible: true }).click();
    await page.waitForURL('**/auth/login');
    await login(fixture.seller2, true);
    await page.getByText('Aucun produit trouvé', { exact: false }).first().waitFor();
    assert.equal(await page.getByText(officialName, { exact: true }).count(), 0, 'Seller A cache never appears for seller B after SPA logout/login');
    await open();
    analysis = await upload(officialCsv, 'modele-rempli.csv');
    assert.equal(analysis.canImport, true);
    result = await execute();
    assert.equal(result.importedCount, 1, 'Independent seller receipt accepts the same CSV');
    await dialog.getByRole('button', { name: /Fermer/ }).last().click();
    await page.getByText(officialName, { exact: true }).filter({ visible: true }).first().waitFor();
    const secondCatalogue = await page.request.get(`${fixture.apiUrl}/api/products?size=100`, { headers: { Authorization: `Bearer ${fixture.seller2.token}` } });
    assert.equal(secondCatalogue.status(), 200);
    const secondProducts = (await secondCatalogue.json()).content;
    assert.equal(secondProducts.length, 1);
    assert.equal(secondProducts[0].sellerId, fixture.seller2.id);
    pass('SPA account transition clears tenant catalogue view; the same file imports once for a second seller');

    await page.getByRole('button', { name: 'Nouveau produit', exact: true }).click();
    const productDialog = page.getByRole('dialog', { name: 'Ajouter un produit', exact: true });
    await productDialog.waitFor();
    assert.doesNotMatch(await productDialog.innerText(), /SKU|Référence/i);
    assert.equal(await productDialog.locator('[name=sku], [name=reference]').count(), 0);
    const manualName = `Produit manuel ${run}`;
    await productDialog.getByLabel('Nom du produit', { exact: true }).fill(manualName);
    await productDialog.getByLabel('Prix (MAD)', { exact: true }).fill('42.50');
    await productDialog.getByLabel('Quantité stock', { exact: true }).fill('2');
    await productDialog.getByLabel('Description', { exact: true }).fill('Création sans référence commerciale');
    await capture(1440, 'product-form', productDialog);
    await capture(390, 'product-form', productDialog);
    await page.setViewportSize({ width: 1440, height: 900 });
    const createResponse = page.waitForResponse(r => new URL(r.url()).pathname === '/api/products' && r.request().method() === 'POST');
    await productDialog.getByRole('button', { name: 'Créer le produit', exact: true }).click();
    const createdResponse = await createResponse;
    assert.equal(createdResponse.status(), 201);
    const created = await createdResponse.json();
    assert.equal(Object.hasOwn(created, 'sku'), false);
    await productDialog.waitFor({ state: 'hidden' });
    await page.getByRole('button', { name: `Modifier ${manualName}`, exact: true }).filter({ visible: true }).click();
    const editDialog = page.getByRole('dialog', { name: 'Modifier le produit', exact: true });
    await editDialog.waitFor();
    assert.doesNotMatch(await editDialog.innerText(), /SKU|Référence/i);
    await editDialog.getByLabel('Prix (MAD)', { exact: true }).fill('43.50');
    const editResponse = page.waitForResponse(r => new URL(r.url()).pathname === `/api/products/${created.id}` && r.request().method() === 'PUT');
    await editDialog.getByRole('button', { name: 'Enregistrer', exact: true }).click();
    const updatedResponse = await editResponse;
    assert.equal(updatedResponse.status(), 200);
    const updated = await updatedResponse.json();
    assert.equal(updated.id, created.id);
    assert.equal(updated.sellerId, fixture.seller2.id);
    assert.equal(Number(updated.price), 43.5);
    assert.equal(Object.hasOwn(updated, 'sku'), false);
    await editDialog.waitFor({ state: 'hidden' });
    pass('Manual create and edit contain no reference field; update preserves product UUID and seller; desktop/mobile forms');

    await open();
    const legacyName = `Anciennes colonnes ${run}`;
    const legacyCsv = `name,price,stock,sku,reference,id\n${legacyName},10,1,OLD-001,EXTERNAL-001,external-id\n`;
    analysis = await upload(legacyCsv, 'anciennes-colonnes.csv');
    assert.equal(analysis.canImport, true);
    assert.equal(Object.hasOwn(analysis.mappings, 'sku'), false);
    assert.equal(Object.hasOwn(analysis.preview[0], 'sku'), false);
    await dialog.getByRole('button', { name: 'Modifier les colonnes', exact: true }).click();
    assert.equal(await dialog.locator('select').count(), 5);
    assert.equal(await dialog.locator('#csv-column-sku').count(), 0);
    await confirmMapping();
    await execute();
    await open();
    await upload(legacyCsv.replace(',10,1,', ',20,2,'), 'anciennes-colonnes-modifiees.csv');
    await execute();
    await dialog.getByRole('button', { name: /Fermer/ }).last().click();
    const catalogueAfter = await page.request.get(`${fixture.apiUrl}/api/products?size=100`, { headers: { Authorization: `Bearer ${fixture.seller2.token}` } });
    assert.equal(catalogueAfter.status(), 200);
    const legacyProducts = (await catalogueAfter.json()).content.filter(product => product.name === legacyName);
    assert.equal(legacyProducts.length, 2);
    assert.notEqual(legacyProducts[0].id, legacyProducts[1].id);
    assert.deepEqual(legacyProducts.map(product => Number(product.price)).sort((a, b) => a - b), [10, 20]);
    assert.ok(legacyProducts.every(product => !Object.hasOwn(product, 'sku') && product.sellerId === fixture.seller2.id));
    pass('Legacy reference columns are ignored; mapping offers five fields; changed file creates new UUIDs without name matching');

    if (process.env.PRODUCT_IMPORT_CATALOGUE) {
      await open();
      analysis = await upload(fs.readFileSync(process.env.PRODUCT_IMPORT_CATALOGUE, 'utf8'), 'catalogue-70.csv');
      assert.equal(analysis.rowCount, 70);
      assert.equal(analysis.validRows, 70);
      assert.equal(analysis.canImport, true);
      assert.equal(await dialog.locator('select').count(), 0);
      assert.doesNotMatch(await dialog.innerText(), /SKU|Référence|mettre à jour/i);
      await capture(1440, 'catalogue-70-preview');
      result = await execute();
      assert.equal(result.importedCount, 70);
      assert.equal(Object.hasOwn(result, 'updatedCount'), false);
      await dialog.getByRole('button', { name: /Fermer/ }).last().click();
      pass('Original 70-row CSV with external ID is accepted in isolated database; no reference UI or update counters');
    }
    const exported = page.waitForEvent('download');
    await page.getByRole('button', { name: 'Exporter', exact: true }).click();
    const exportPath = path.join(output, 'downloaded-export.csv');
    await (await exported).saveAs(exportPath);
    const exportedHeader = fs.readFileSync(exportPath, 'utf8').replace(/^\uFEFF/, '').trim().split(/\r?\n/)[0];
    assert.equal(exportedHeader, 'Name,Price,Stock Quantity,Category,Description');
    pass('Catalogue export contains five business columns, with no SKU or internal UUID');
    assert.deepEqual(pageErrors, []);
    assert.equal(responses.some(r => r.status >= 500), false, 'No import 5xx');
    publish('PASS');
  } catch (error) {
    publish('FAIL', error.message);
    await page.screenshot({ path: path.join(output, 'failure.png'), fullPage: true }).catch(() => {});
    throw error;
  } finally { await browser.close(); }
})().catch(error => { console.error(error); process.exitCode = 1; });
