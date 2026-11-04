#!/usr/bin/env node
/* AST-based localization audit. This reports source evidence, not rendered-route coverage. */
const fs = require('node:fs');
const path = require('node:path');
const ts = require('typescript');
const ROOT = path.resolve(__dirname, '..');
const UI_ATTRIBUTES = new Set(['title', 'label', 'description', 'placeholder', 'alt', 'aria-label', 'aria-description', 'ariaLabel', 'emptyLabel', 'helper', 'loadingText', 'message']);
const UI_PROPERTIES = new Set(['label', 'title', 'description', 'placeholder', 'helper', 'message', 'error', 'emptyLabel']);
const FEEDBACK_CALL = /^(?:toast(?:Success|Error|Info|Warning)?|alert|confirm|set(?:Error|FormError|Success|SuccessMessage|StatusMessage))$/;
// Exact brand names and documented format/schema examples are intentionally stable in both languages.
const STABLE_TEXT = new Set(['SmartTijara', 'WhatsApp', 'Instagram', 'Google', 'Meta', 'MAD', 'CSV', 'UTF-8', 'PRO', 'STARTER', 'FREE', 'Pro', 'Starter', 'Free', 'Premium', 'Facebook', 'https://exemple.com/image.jpg', 'https://example.com/image.jpg', 'https://example.com', 'support@smarttijara.com', 'العربية', 'Français']);
const SOURCE_EXCEPTIONS = [{ file: 'app/auth/_components/auth-shell.tsx', text: 'SA', reason: 'Initials of the illustrative customer avatar; sample customer data.' }, { file: 'app/auth/_components/auth-shell.tsx', text: 'Sara A.', reason: 'Illustrative customer name; sample customer data.' }, { file: 'components/landing/DashboardInteractivePreview.tsx', text: 'ST', reason: 'SmartTijara brand monogram.' }, { file: 'components/landing/HomeContent.tsx', text: 'W', reason: 'WhatsApp brand initial used as a decorative icon.' }, { file: 'components/landing/HomeContent.tsx', text: 'I', reason: 'Instagram brand initial used as a decorative icon.' }];
const hasLetters = value => /[\p{L}]/u.test(value);
const normalized = value => value.replace(/\s+/g, ' ').trim();
function filesUnder(directory) {
  if (!fs.existsSync(directory)) return [];
  return fs.readdirSync(directory, { withFileTypes: true }).flatMap(entry => entry.isDirectory()
    ? filesUnder(path.join(directory, entry.name)) : /\.(?:ts|tsx)$/.test(entry.name) ? [path.join(directory, entry.name)] : []);
}
function sourceFile(filename) {
  return ts.createSourceFile(filename, fs.readFileSync(filename, 'utf8'), ts.ScriptTarget.Latest, true, filename.endsWith('.tsx') ? ts.ScriptKind.TSX : ts.ScriptKind.TS);
}
function unwrap(node) {
  while (node && (ts.isAsExpression(node) || ts.isSatisfiesExpression(node) || ts.isParenthesizedExpression(node))) node = node.expression;
  return node;
}
function propertyName(node) { return node && (ts.isIdentifier(node) || ts.isStringLiteral(node) || ts.isNumericLiteral(node)) ? node.text : undefined; }
function visit(node, callback) { callback(node); ts.forEachChild(node, child => visit(child, callback)); }
function where(tree, node) { return { file: path.relative(ROOT, tree.fileName), line: tree.getLineAndCharacterOfPosition(node.getStart(tree)).line + 1 }; }
function catalog(tree) {
  const values = { ar: {}, fr: {} }, findings = [];
  visit(tree, node => {
    if (!ts.isVariableDeclaration(node) || !['ar', 'fr'].includes(node.name.getText(tree))) return;
    const locale = node.name.getText(tree), object = unwrap(node.initializer);
    if (!object || !ts.isObjectLiteralExpression(object)) { findings.push({ type: 'nonliteral-catalog', locale, ...where(tree, node) }); return; }
    for (const entry of object.properties) {
      if (!ts.isPropertyAssignment(entry)) { findings.push({ type: 'nonliteral-entry', locale, ...where(tree, entry) }); continue; }
      const key = propertyName(entry.name), value = unwrap(entry.initializer);
      if (!key || !(ts.isStringLiteral(value) || ts.isNoSubstitutionTemplateLiteral(value))) { findings.push({ type: 'nonliteral-value', locale, key, ...where(tree, entry) }); continue; }
      if (Object.hasOwn(values[locale], key)) findings.push({ type: 'duplicate-key', locale, key, ...where(tree, entry) });
      values[locale][key] = value.text;
      if (!value.text.trim()) findings.push({ type: 'empty-value', locale, key, ...where(tree, entry) });
      if (/[{}]/.test(value.text.replace(/\{\w+\}/g, ''))) findings.push({ type: 'invalid-placeholder', locale, key, ...where(tree, entry) });
    }
  });
  return { values, findings };
}
const placeholders = value => [...value.matchAll(/\{(\w+)\}/g)].map(match => match[1]).sort();
function visibleText(value) {
  const text = normalized(value);
  return hasLetters(text) && !STABLE_TEXT.has(text) && !/^#?(?:CMD|ORD|ST)-[0-9]+$/.test(text) && !/^(?:https?:\/\/|\+?\d[\d\s().-]*$)/.test(text);
}
function feedbackAncestor(node, tree) {
  let parent = node.parent;
  for (let depth = 0; parent && depth < 4; depth++, parent = parent.parent) {
    if (ts.isCallExpression(parent)) {
      const callee = parent.expression.getText(tree).split('.').pop();
      return FEEDBACK_CALL.test(callee);
    }
    if (ts.isFunctionLike(parent)) break;
  }
  return false;
}
function isVisibleExpression(node, tree) {
  let child = node, current = node.parent;
  while (current) {
    if (ts.isCallExpression(current)) return false; // Translation params, callbacks and formatters have their own checks.
    if (ts.isJsxExpression(current)) return ts.isJsxAttribute(current.parent)
      ? UI_ATTRIBUTES.has(current.parent.name.getText(tree))
      : ts.isJsxElement(current.parent) || ts.isJsxFragment(current.parent);
    if (ts.isConditionalExpression(current)) {
      if (current.condition === child) return false; // Predicates select UI; they are not rendered text.
    } else if (ts.isBinaryExpression(current)) {
      if (![ts.SyntaxKind.BarBarToken, ts.SyntaxKind.QuestionQuestionToken, ts.SyntaxKind.AmpersandAmpersandToken].includes(current.operatorToken.kind)) return false;
      if (current.operatorToken.kind === ts.SyntaxKind.AmpersandAmpersandToken && current.left === child) return false;
    } else if (!(ts.isParenthesizedExpression(current) || ts.isAsExpression(current))) return false;
    child = current;
    current = current.parent;
  }
  return false;
}
function collectSource(tree, knownKeys, prefixes) {
  const hardcoded = [], classifiedExceptions = [], missingKeys = [], references = new Set(), dynamicReferences = [];
  const stateInitializers = new Map();
  visit(tree, node => {
    if (ts.isVariableDeclaration(node) && ts.isArrayBindingPattern(node.name) && node.initializer && ts.isCallExpression(node.initializer) && /^(?:useState|React.useState)$/.test(node.initializer.expression.getText(tree))) {
      const first = node.initializer.arguments[0];
      if (first && (ts.isStringLiteral(first) || ts.isNoSubstitutionTemplateLiteral(first))) stateInitializers.set(node.name.elements[0]?.name?.getText(tree), first);
    }
  });
  const add = (node, text, kind) => {
    if (!visibleText(text)) return;
    const item = { ...where(tree, node), kind, text: normalized(text) };
    const exception = SOURCE_EXCEPTIONS.find(allowed => allowed.file === item.file && allowed.text === item.text);
    if (exception) classifiedExceptions.push({ ...item, reason: exception.reason }); else hardcoded.push(item);
  };
  visit(tree, node => {
    if (ts.isJsxText(node)) add(node, node.text, 'jsx-text');
    if (ts.isIdentifier(node) && stateInitializers.has(node.text) && isVisibleExpression(node, tree)) {
      const initial = stateInitializers.get(node.text);
      if (!knownKeys.has(initial.text)) add(initial, initial.text, 'visible-state-initializer');
    }
    if (ts.isStringLiteral(node) || ts.isNoSubstitutionTemplateLiteral(node)) {
      const value = node.text, parent = node.parent;
      if (isVisibleExpression(node, tree) && !knownKeys.has(value)) add(node, value, 'jsx-expression');
      if (/^[a-zA-Z][\w]*\.[a-zA-Z][\w.]*$/.test(value) && prefixes.has(value.split('.')[0])) {
        references.add(value);
        if (!knownKeys.has(value)) missingKeys.push({ ...where(tree, node), key: value });
      }
      if (ts.isJsxAttribute(parent) && UI_ATTRIBUTES.has(parent.name.getText(tree))) add(node, value, 'jsx-attribute');
      if (ts.isPropertyAssignment(parent) && parent.initializer === node && UI_PROPERTIES.has(propertyName(parent.name))) {
        // Error keys, backend identifiers and HTML semantics are not display copy.
        if (!knownKeys.has(value) && !/^[A-Z][A-Z_]+$/.test(value) && value !== '—') add(node, value, 'ui-property');
      }
      if (feedbackAncestor(node, tree) && !knownKeys.has(value) && !/^[a-z]+(?:_[a-z0-9]+)+$/.test(value)) add(node, value, 'feedback-literal');
    }
    if (ts.isTemplateExpression(node)) {
      const parent = node.parent;
      const text = node.head.text + node.templateSpans.map(span => `{…}${span.literal.text}`).join('');
      const jsx = ts.isJsxExpression(parent) && ((ts.isJsxAttribute(parent.parent) && UI_ATTRIBUTES.has(parent.parent.name.getText(tree))) || ts.isJsxElement(parent.parent) || ts.isJsxFragment(parent.parent));
      if (jsx && hasLetters(text.replace(/\{…\}/g, ''))) add(node, text, 'jsx-template');
      if (feedbackAncestor(node, tree) && !prefixes.has(node.head.text.split('.')[0])) add(node, text, 'feedback-template');
    }
    if (ts.isCallExpression(node) && /^(?:t|translate|translateForLocale)$/.test(node.expression.getText(tree))) {
      const argument = node.arguments[node.expression.getText(tree) === 'translateForLocale' ? 1 : 0];
      if (argument && !(ts.isStringLiteral(argument) || ts.isNoSubstitutionTemplateLiteral(argument))) {
        if (ts.isTemplateExpression(argument)) {
          const pieces = [argument.head.text, ...argument.templateSpans.map(span => span.literal.text)];
          const escaped = pieces.map(piece => piece.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'));
          const pattern = new RegExp(`^${escaped.join('[^.]+')}$`);
          const matches = [...knownKeys].filter(key => pattern.test(key));
          dynamicReferences.push({ ...where(tree, node), expression: argument.getText(tree), resolvedKeys: matches });
          for (const key of matches) references.add(key);
          if (!matches.length) missingKeys.push({ ...where(tree, node), key: argument.getText(tree) });
        } else dynamicReferences.push({ ...where(tree, node), expression: argument.getText(tree), resolvedKeys: null });
      }
    }
  });
  return { hardcoded, classifiedExceptions, missingKeys, references: [...references], dynamicReferences };
}
function statusCoverage(root = ROOT) {
  const api = sourceFile(path.join(root, 'lib/api.ts'));
  let conversationStatuses = [], orderStatuses = [];
  const union = type => type && ts.isUnionTypeNode(type) ? type.types.filter(ts.isLiteralTypeNode).map(item => ts.isStringLiteral(item.literal) ? item.literal.text : null).filter(Boolean) : [];
  visit(api, node => {
    if (ts.isTypeAliasDeclaration(node) && node.name.text === 'ConversationStatus') conversationStatuses = union(node.type);
    if (ts.isInterfaceDeclaration(node) && node.name.text === 'OrderDTO') orderStatuses = union(node.members.find(member => propertyName(member.name) === 'status')?.type);
  });
  const mappingKeys = (filename, name) => {
    let keys = [];
    visit(sourceFile(path.join(root, filename)), node => {
      if (ts.isVariableDeclaration(node) && propertyName(node.name) === name && ts.isObjectLiteralExpression(unwrap(node.initializer))) keys = unwrap(node.initializer).properties.map(entry => propertyName(entry.name)).filter(Boolean);
    });
    return keys;
  };
  const conversationMapped = mappingKeys('app/dashboard/customers/types.ts', 'STATUS_META');
  const orderMapped = mappingKeys('app/dashboard/customers/components/CompactOrderCard.tsx', 'STATUS');
  return { conversation: { actual: conversationStatuses, mapped: conversationMapped, missing: conversationStatuses.filter(value => !conversationMapped.includes(value)) }, orders: { actual: orderStatuses, mapped: orderMapped, missing: orderStatuses.filter(value => !orderMapped.includes(value)) } };
}
function audit(root = ROOT) {
  const dictionaries = { ar: {}, fr: {} }, catalogFindings = [], catalogFiles = filesUnder(path.join(root, 'lib/i18n/catalogs'));
  for (const filename of catalogFiles) {
    const tree = sourceFile(filename), result = catalog(tree);
    catalogFindings.push(...result.findings);
    for (const locale of ['ar', 'fr']) for (const [key, value] of Object.entries(result.values[locale])) {
      if (Object.hasOwn(dictionaries[locale], key)) catalogFindings.push({ type: 'duplicate-domain-key', locale, key, file: path.relative(root, filename) });
      dictionaries[locale][key] = value;
    }
  }
  const keys = new Set([...Object.keys(dictionaries.ar), ...Object.keys(dictionaries.fr)]);
  for (const key of keys) {
    for (const locale of ['ar', 'fr']) if (!Object.hasOwn(dictionaries[locale], key)) catalogFindings.push({ type: 'missing-locale-key', locale, key });
    if (dictionaries.ar[key] !== undefined && dictionaries.fr[key] !== undefined && JSON.stringify(placeholders(dictionaries.ar[key])) !== JSON.stringify(placeholders(dictionaries.fr[key]))) catalogFindings.push({ type: 'placeholder-mismatch', key, ar: placeholders(dictionaries.ar[key]), fr: placeholders(dictionaries.fr[key]) });
  }
  const pluralFamilies = new Set([...keys].filter(key => /\.(?:zero|one|two|few|many|other)$/.test(key)).map(key => key.replace(/\.[^.]+$/, '')));
  for (const family of pluralFamilies) for (const category of new Intl.PluralRules('ar').resolvedOptions().pluralCategories) {
    if (!keys.has(`${family}.${category}`)) catalogFindings.push({ type: 'missing-plural-category', key: `${family}.${category}` });
  }
  const prefixes = new Set([...keys].map(key => key.split('.')[0]));
  const sources = ['app', 'components', 'hooks', 'lib'].flatMap(folder => filesUnder(path.join(root, folder))).filter(filename => !filename.includes(`${path.sep}i18n${path.sep}`));
  const hardcoded = [], classifiedExceptions = [], missingKeys = [], dynamicReferences = [], references = new Set();
  for (const filename of sources) {
    const found = collectSource(sourceFile(filename), keys, prefixes);
    hardcoded.push(...found.hardcoded); classifiedExceptions.push(...found.classifiedExceptions); missingKeys.push(...found.missingKeys); dynamicReferences.push(...found.dynamicReferences); found.references.forEach(key => references.add(key));
  }
  const routes = sources.filter(filename => /\/app\/(?:.*\/)?page\.tsx$/.test(filename)).map(filename => ({ file: path.relative(root, filename), route: '/' + path.relative(path.join(root, 'app'), path.dirname(filename)).replaceAll(path.sep, '/').replace(/^\.$/, '') }));
  const statuses = statusCoverage(root);
  const unique = findings => [...new Map(findings.map(item => [JSON.stringify(item), item])).values()];
  return { summary: { catalogs: catalogFiles.length, arabicKeys: Object.keys(dictionaries.ar).length, frenchKeys: Object.keys(dictionaries.fr).length, referencedKeys: references.size, sourceFilesAudited: sources.length, routesAudited: routes.length, catalogIssues: catalogFindings.length, missingStatusMappings: statuses.conversation.missing.length + statuses.orders.missing.length, missingReferences: missingKeys.length, hardcodedFindings: hardcoded.length, classifiedSampleData: classifiedExceptions.length, dynamicReferencesRequiringReview: dynamicReferences.filter(item => item.resolvedKeys === null).length }, statuses, catalogFindings, missingKeys: unique(missingKeys), hardcoded: unique(hardcoded), classifiedExceptions: unique(classifiedExceptions), dynamicReferences, routes, notice: 'AST findings require human classification. Source scans do not prove 100% rendered coverage or functional correctness.' };
}
module.exports = { audit, catalog, collectSource, placeholders, sourceFile, statusCoverage, STABLE_TEXT, SOURCE_EXCEPTIONS };
if (require.main === module) {
  const report = audit();
  if (process.argv.includes('--json')) console.log(JSON.stringify(report, null, 2));
  else {
    console.log(JSON.stringify(report.summary, null, 2));
    for (const finding of [...report.catalogFindings, ...report.missingKeys]) console.log(`ERROR ${finding.file ?? 'catalog'}:${finding.line ?? 0} ${finding.type ?? 'missing-reference'} ${finding.key}`);
    for (const finding of report.hardcoded) console.log(`REVIEW ${finding.file}:${finding.line} [${finding.kind}] ${finding.text}`);
    console.log(report.notice);
  }
  process.exitCode = report.catalogFindings.length || report.missingKeys.length || report.summary.missingStatusMappings || (process.argv.includes('--strict') && report.hardcoded.length) ? 1 : 0;
}
