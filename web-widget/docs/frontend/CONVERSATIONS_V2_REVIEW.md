# SmartTijara — Premium Conversations UI V2

## 1. Problèmes UX constatés

Sur téléphone, navigation, titre de page et en-tête client consommaient trop de hauteur. Le bandeau IA répétait l’action disponible dans l’en-tête. Les aperçus n’utilisaient qu’une ligne, certains contrôles étaient trop petits, et les menus pouvaient être coupés par la liste virtualisée. Le suivi des nouveaux messages était calculé après leur affichage : une longue réponse pouvait empêcher le défilement attendu. L’historique chargé au-dessus ne conservait pas un ancrage explicite.

## 2. Fichiers modifiés pour cette demande

- [page.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/page.tsx) : présentation responsive, recherche/filtres, actions inférieures et défilement.
- [customers.module.css](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/customers.module.css) : tokens de la messagerie, proportions, contexte et cibles tactiles.
- [CustomerHeader.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/CustomerHeader.tsx) : en-tête et disposition des actions autorisées.
- [ConversationRow.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/ConversationRow.tsx) : sélection native, aperçu, source et menu séparé.
- [ContextMenu.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/ContextMenu.tsx) : réutilisation du menu accessible existant.
- [ChatBubble.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/ChatBubble.tsx) : lisibilité, langue, largeur et couleurs.
- [conversation-components.module.css](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/conversation-components.module.css) : styles des composants.
- [CustomerContextDialog.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/CustomerContextDialog.tsx) : fermeture 44px.
- [layout.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/layout.tsx) : agrandissement des cibles navigation/déconnexion seulement ; le bouton de réduction garde son cercle visible de24px dans une cible44px.
- [DESIGN.md](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/docs/frontend/DESIGN.md), ce rapport et `output/visual-qa/conversations-v2/` : documentation et preuves.

Les autres changements présents dans le checkout précèdent cette demande.

## 3. Mobile

Jusqu’à640px inclus, une vue principale : liste ou discussion. Le titre de page disparaît dans le chat, la navigation principale reste accessible. La première barre client mesure 68px. Statut et action secondaire restent dessous. Pour les conversations où la prise en charge est autorisée, un unique bouton principal occupe le bas ; le composer reste réservé à `HUMAN_TAKEN`. La réouverture d’une conversation résolue utilise également une unique action inférieure sur mobile ; le bandeau explicatif redondant a été retiré. Résolution, réouverture et retour à l’IA conservent leurs conditions existantes. Saisie `dir="auto"`, safe area et structure flexible sans élément fixe au-dessus du clavier.

## 4. Tablette et desktop

À partir de641px, liste et discussion coexistent. La liste s’adapte de256 à340px, et atteint340px à1440px. Le contexte conserve la modale native existante, avec ses commandes et onglets : son ouverture ne réduit pas la largeur du chat. L’en-tête conserve la prise en charge sur desktop ; le bas affiche une courte indication IA. Bulles compactes, plafonnées à600px et contenues dans un fil de880px.

## 5. Couleurs

Palette limitée à la messagerie, conformément au nouveau brief : page `#F5F8FA`, blanc, surface secondaire `#F0F4F7`, texte `#17313E`, secondaire `#586B77`, bordure `#DCE5EB`, action `#0C7C61` (survol `#0A7057`). Le pétrole de la sidebar `#0B2D39`, sa sélection `#174B52` et le mint `#70D9B4` restent identiques.

Client blanc ; IA `#F5F3FF` / bordure `#DDD6FE` / label `#6D28D9` ; réponse humaine cyan très clair `#ECFEFF` / label `#0E7490`. Badges humains bleus `#1D4ED8` sur `#DBEAFE`, résolution `#047857` sur `#D1FAE5`, attention orange `#B45309` sur `#FEF3C7`, erreur/action requise rose `#BE123C` sur `#FFE4E6`. Les mappings des états existants sont conservés.

## 6. Composants réutilisés

`ConversationStatusBadge`, `CustomerAvatar`, `RelativeTime`, `MarkdownText`, `Select`, `Button`, `ActionMenu`, `CustomerContextPanel`, `CustomerContextDialog`, les dialogs client et les états de chargement/vides existants. Icônes SVG Lucide déjà installées. Aucune dépendance ajoutée.

## 7. Fonctionnalités préservées

Recherche locale, filtres et compteurs, virtualisation/pagination, sélection, création/édition/suppression avec confirmation, prise en charge, résolution/réouverture, reprise IA, envoi optimiste et récupération du brouillon après erreur, SSE et invalidation des commandes, onglets et actions de commande. Aucun changement backend, API, auth, modèle, payload ou requête métier.

Le défilement mémorise l’intention du lecteur avant l’arrivée d’un message. L’historique ajouté au-dessus conserve la position ; retour puis réouverture mobile conserve une lecture ancienne. Les clés des messages restent stables. Ces changements concernent la présentation, pas les requêtes ni le reducer.

## 8. Tests responsive

Chromium, dix largeurs : **320, 360, 390, 430, 640, 768, 1024, 1280, 1440 et 1920 px**. Liste, discussion IA, discussion humaine et contexte testés séparément. La passe finale sur `localhost:3000` produit 57 captures/états et 111 contrôles réussis. Aucun débordement horizontal, double défilement de page, contrôle visible sous 44px ou erreur de contraste mesurée. La première barre client mobile mesure 68px ; à 390 px, les messages commencent environ 100px plus haut que dans la version initiale.

Le linter visuel partagé remonte 635 alertes brutes, toutes classées dans la revue : troncatures prévues, défilement interne, labels accessibles masqués, séparateur décoratif et limites du calcul alpha. **Zéro alerte non classée**, zéro alerte du contrôle de contraste avec composition alpha. Les captures ont été inspectées ; une réservation d’espace dans l’aperçu empêche le menu de recouvrir le texte.

## 9. Tests fonctionnels

**111/111 contrôles réussis**, zéro erreur runtime : recherche/effacement/résultat vide, six options de filtre et compteurs, sélection/retour, création annulée, menu de ligne par clavier, édition/suppression annulées, prise en charge, envoi une seule fois et raccourcis, brouillon récupéré après erreur, résolution/réouverture/reprise IA, contexte/onglets/commandes/focus, changement de client, états chargement/vide/erreur.

SSE : connexion unique, message ajouté, invalidation des commandes, suivi au bas même pour une longue réponse, lecture ancienne conservée, ancrage de l’historique, retour/réouverture mobile et indicateur réel direct/reconnexion/direct. Transitions normales et reduced motion contrôlées. Les API, commandes et streams sont simulés dans les tests : aucune donnée réelle modifiée.

La suite existante [customer-workspace.browser.cjs](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/tests/customer-workspace.browser.cjs) passe également sur la version de production locale. La comparaison AST confirme 31 déclarations métier et 11 appels API identiques au snapshot initial ; 11 composants métier sont identiques octet par octet.

## 10. Captures avant/après

Les données affichées sont des fixtures de validation. Les captures initiales sont conservées avant toute modification de cette demande. Comparaisons rapides : [discussion mobile](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/comparison-ai-390.png), [liste mobile](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/comparison-list-390.png), [desktop](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/comparison-ai-1440.png).

| Largeur | Liste | IA | Humain | Contexte |
| --- | --- | --- | --- | --- |
| 390px | [Avant](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/before/list-390.png) / [Après](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/deployed/list-390.png) | [Avant](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/before/ai-390.png) / [Après](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/deployed/ai-390.png) | [Avant](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/before/human-390.png) / [Après](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/deployed/human-390.png) | [Avant](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/before/context-390.png) / [Après](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/deployed/context-390.png) |
| 430px | [Avant](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/before/list-430.png) / [Après](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/deployed/list-430.png) | [Avant](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/before/ai-430.png) / [Après](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/deployed/ai-430.png) | [Avant](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/before/human-430.png) / [Après](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/deployed/human-430.png) | [Avant](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/before/context-430.png) / [Après](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/deployed/context-430.png) |
| 768px | [Avant](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/before/list-768.png) / [Après](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/deployed/list-768.png) | [Avant](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/before/ai-768.png) / [Après](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/deployed/ai-768.png) | [Avant](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/before/human-768.png) / [Après](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/deployed/human-768.png) | [Avant](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/before/context-768.png) / [Après](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/deployed/context-768.png) |
| 1024px | [Avant](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/before/list-1024.png) / [Après](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/deployed/list-1024.png) | [Avant](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/before/ai-1024.png) / [Après](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/deployed/ai-1024.png) | [Avant](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/before/human-1024.png) / [Après](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/deployed/human-1024.png) | [Avant](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/before/context-1024.png) / [Après](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/deployed/context-1024.png) |
| 1440px | [Avant](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/before/list-1440.png) / [Après](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/deployed/list-1440.png) | [Avant](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/before/ai-1440.png) / [Après](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/deployed/ai-1440.png) | [Avant](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/before/human-1440.png) / [Après](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/deployed/human-1440.png) | [Avant](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/before/context-1440.png) / [Après](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/deployed/context-1440.png) |

Rapports : [tests navigateur](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/deployed/report.json), [audit visuel](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/deployed/visual-lint-review.json), [préservation métier](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/preservation.json), [gates techniques](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/gates.json).

## 11. Gates techniques

- `npm run lint` : réussi, aucune erreur/alerte ESLint.
- `npm run typecheck` : réussi.
- `npm run build` : réussi,13 pages générées.
- `git diff --check` : réussi.
- Tests unitaires realtime, stream partagé, retries et récupération catalogue :14/14 réussis.
- Build Docker et mise à jour du seul frontend local : réussis.
- Aucun changement des sources applicatives entre le build validé et la QA finale, vérifié par SHA256.

Les premiers essais QA sont conservés séparément : interruption de disponibilité locale, puis synchronisation des tests avec le chargement réel des messages et la réponse d’envoi (au lieu de l’apparition du message optimiste). La relance complète finale passe. Les notices Next.js existantes sur le workspace root et la dépréciation de `next lint` restent non bloquantes.

## 12. Points encore ouverts

Aucune régression fonctionnelle ou anomalie visuelle détectée dans les scénarios vérifiés. Le clavier a été simulé par une saisie focalisée et un viewport réduit à 390 × 500px ; un essai physique Safari/iOS n’a pas été réalisé. La validation business passe sur des fixtures, sans mutations de données de production. La version est servie sur [Conversations](http://localhost:3000/dashboard/customers).

### Correction vérifiée après le signalement utilisateur

La capture utilisateur montrait l’état Résolu, dont la réouverture restait dans l’en-tête. Cet état a été harmonisé avec la barre inférieure mobile ; desktop conserve le bouton dans l’en-tête. L’en-tête mobile est réduit de121 à109px. Le bouton unique mesure44px et conserve le handler `handleTakeover` existant.

Validation supplémentaire :59/59 contrôles sur316,390,640,641,768 et1440px, sans erreur runtime, contraste ou débordement. Le cycle rouvrir → humain → résoudre → rouvrir → IA passe avec des appels simulés. Lint, typecheck, build et diff-check passent à nouveau.

La vérification dans l’onglet réel a révélé que le conteneur API existant était en état Created : il a été démarré, sans modification de code ni de configuration backend. Le service est sain et la liste réelle charge à nouveau. La conversation de la capture est ouverte dans l’onglet utilisateur ; le bouton Rouvrir est vérifié en bas, activé, couleur RGB(12,124,97), hauteur44px, sans débordement. Aucune action métier réelle de réouverture ou d’envoi n’a été exécutée.

[Capture de l’onglet réel](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/resolved-fix/actual-browser.jpg) · [Rapport complémentaire](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-v2/resolved-fix/report.json).
