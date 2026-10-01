# SmartTijara — couleurs du dashboard clair

> Historique de la première passe. La palette et le menu ont ensuite évolué à la demande de l’utilisateur ; voir `DASHBOARD_VIVID_NAVIGATION_REVIEW.md` et `DESIGN.md` pour la version actuelle.

30 septembre 2026. Direction validée par l’utilisateur : **garder le design clair actuel et améliorer ses couleurs**. Cette décision remplace les fonds sombres du brief joint. Travail de présentation uniquement, réalisé avec les skills `frontend-design-codex` et `ui-ux`.

## 1. Problèmes identifiés

Le vert/pétrole portait trop de fonctions : marque, chiffres, commandes, avatars et navigation. L’IA et les commandes utilisaient des bleus proches. Les badges de conversation avaient plusieurs implémentations. Le graphique se distinguait peu du reste. Le badge « Lead chaud » échouait légèrement au contrôle de contraste initial. Les surfaces translucides des menus n’aidaient pas la lecture.

## 2. Fichiers modifiés

- Fondation : `app/commerce.css`, `tailwind.config.ts`, `components/ui/commerce.tsx`.
- Pilotage : `components/Overview.tsx`, `components/overview/StatsBar.tsx`, `components/overview/OrdersChart.tsx`.
- Statuts partagés : nouveau `components/ConversationStatusBadge.tsx`, `app/dashboard/customers/types.ts`.
- Conversations : `app/dashboard/customers/page.tsx` et ses composants `ChatBubble`, `CompactOrderCard`, `ConversationRow`, `CustomerAvatar`, `CustomerContextPanel`, `CustomerHeader`.
- Autres surfaces : `app/dashboard/layout.tsx`, `app/dashboard/products/page.tsx`, `app/dashboard/personalization/page.tsx`, `app/dashboard/settings/page.tsx`.
- Documentation : `docs/frontend/DESIGN.md`, ce rapport. Captures et résultats dans `output/visual-qa/light-color-polish/`.

Les modifications présentes avant cette intervention ont été conservées. Aucun changement backend, API, authentification, calcul métier, état ou gestionnaire d’événement. Les attributs `lang`/`dir` du layout étaient déjà présents dans la sauvegarde initiale.

## 3. Palette finale

Les primitives `--dash-*` sont centralisées sous `.commerce-app`, puis consommées par les couleurs sémantiques et les composants. Les anciennes classes Tailwind françaises gardent leurs couleurs de repli hors dashboard.

| Token | Valeur | Usage |
|---|---|---|
| `--dash-bg` | `#F5F8FA` | Fond de page |
| `--dash-surface` | `#FFFFFF` | Cartes, menus, fenêtres |
| `--dash-surface-soft` | `#F0F4F7` | Fonds secondaires |
| `--dash-surface-active` | `#EDF7F3` | Accent de sélection |
| `--dash-ink` | `#17313E` | Titres, données et texte principal |
| `--dash-muted` | `#586B77` | Texte secondaire |
| `--dash-border` | `#DCE5EB` | Séparateurs |
| `--dash-input` | `#B6C7D0` | Bordure de contrôle |
| `--dash-emerald` | `#0C7C61` | Action principale |
| `--dash-emerald-hover` | `#09644E` | Survol de l’action principale |
| `--dash-success` | `#16704D` | Réussite et revenus |
| `--dash-blue` | `#315FC5` | Commandes et traitement |
| `--dash-cyan` | `#086C80` | Communication |
| `--dash-violet` | `#7047B8` | IA |
| `--dash-amber` | `#935B08` | Attention et opportunité à suivre |
| `--dash-red` | `#B83D44` | Erreur et action requise |
| `--dash-sidebar` | `#0B2D39` | Navigation |
| `--dash-sidebar-active` | `#174B52` | Navigation sélectionnée |
| `--dash-mint` | `#70D9B4` | Petit repère actif de navigation |

## 4. Hiérarchie des surfaces

Fond gris bleuté très clair → cartes blanches → zones secondaires légèrement teintées. Menus et fenêtres restent blancs opaques, avec une ombre discrète. Le composant `GlassSurface` conserve son API mais ses tokens dashboard désactivent le flou. La séparation repose sur les surfaces et les bordures neutres.

## 5. Convention sémantique

Émeraude : marque/action. Vert : réussite. Bleu : commande/traitement. Cyan : échanges/activité. Violet : IA. Ambre : suivi/attention. Rouge : erreur/annulation/intervention. Gris : identité ou état neutre. Chaque statut associe couleur, libellé et icône.

## 6. KPI

Disposition groupée conservée. Les grands chiffres utilisent l’encre neutre. Seuls les petits conteneurs d’icône et les variations portent les accents : intervention rouge, lead ambre, commande bleue, chiffre d’affaires et panier verts, conversion cyan. Le fond des cellules reste blanc.

## 7. Statuts des commandes

| État existant | Couleur | Icône |
|---|---|---|
| Confirmée | Vert | Validation |
| Expédiée | Bleu | Camion |
| Livrée | Vert | Colis validé |
| Annulée | Rouge | Croix |

Aucun nouvel état métier ajouté. Un état inconnu conserve son libellé avec une présentation neutre.

## 8. Conversations

Sélection cyan très légère, repère latéral cyan et compteur de messages non lus cyan. Avatars neutres. Les corps de message gardent un texte foncé lisible : client sur blanc, réponse humaine sur une très légère teinte cyan, IA sur une très légère teinte violette. Les horodatages sont secondaires.

Statuts partagés sur le pilotage, la liste et le contexte : action requise rouge, lead chaud ambre, géré par l’IA violet, pris en charge bleu, résolu vert.

## 9. IA

Violet réservé aux badges IA, au libellé de l’expéditeur, aux icônes et au témoin d’activité de l’agent. La page des consignes reste une carte blanche et conserve son bouton de sauvegarde émeraude.

## 10. Graphique

La série existante « Commandes confirmées » devient bleue, avec une courbe de 2,5 px et un remplissage de 16 % à transparent. Axes secondaires lisibles, grille neutre, infobulle blanche. Données, calculs, période et interactions conservés.

## 11. Navigation

Sidebar pétrole et item actif légèrement plus clair. Icône et fin repère menthe sur l’item actif. Structure, destinations et comportement de réduction inchangés. Transition limitée aux propriétés concernées.

## 12. Boutons et champs

Action principale émeraude, texte blanc, survol plus foncé. Actions secondaires blanches bordées. Focus clavier visible : contour émeraude de 2 px et halo discret ; validation invalide en rouge. Transitions explicites de couleur, bordure et ombre. Aucun changement des règles de formulaire.

## 13. Comparaison avant/après

27 captures avant et 27 après, aux largeurs 1440, 768 et 390 px : pilotage, graphique, conversations, statuts, commandes, filtre, IA, produits et paramètres. Les commandes et les analyses sont capturées dans leurs emplacements existants.

Les cartes restent sobres ; les icônes permettent de distinguer les KPI, la courbe bleue est plus identifiable et les messages IA se distinguent des réponses humaines. Les boutons principaux ressortent davantage.

| Écran, 1440 px | Avant | Après |
|---|---|---|
| Pilotage | [Capture](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/light-color-polish/before/dashboard-1440.png) | [Capture](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/light-color-polish/after/dashboard-1440.png) |
| Graphique | [Capture](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/light-color-polish/before/analytics-1440.png) | [Capture](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/light-color-polish/after/analytics-1440.png) |
| Conversations | [Capture](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/light-color-polish/before/conversations-1440.png) | [Capture](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/light-color-polish/after/conversations-1440.png) |
| Commandes | [Capture](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/light-color-polish/before/orders-1440.png) | [Capture](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/light-color-polish/after/orders-1440.png) |
| Agent IA | [Capture](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/light-color-polish/before/personalization-1440.png) | [Capture](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/light-color-polish/after/personalization-1440.png) |

## 14. Accessibilité et parcours

Les 27 captures finales et 12 captures d’états ne présentent aucun échec dans l’audit de contraste avec composition des transparences, aucun contrôle sans nom détecté, aucun débordement de page et aucune erreur JavaScript. Le cyan et les avatars ont été corrigés après le premier contrôle. Vérification complémentaire des cinq routes à 1280 et 1024 px.

États vérifiés : vide, chargement, erreur, focus, saisie invalide et infobulle. Tests navigateur existants réussis : filtres, fenêtre produit, navigation, onglets clavier, contexte client, détails et changement de statut de commande, modification client, prise en charge, envoi, résolution, reprise IA et événements SSE. Toutes les requêtes métier de ces tests sont simulées.

Le lint visuel générique signale encore les zones défilantes, textes tronqués, éléments masqués et des contrastes calculés sans composition alpha. Ces signalements ont été confrontés aux captures et à l’audit tenant compte des transparences. Le séparateur décoratif du fil d’Ariane est masqué aux technologies d’assistance. Ce contrôle ciblé ne constitue pas une certification exhaustive d’accessibilité.

Comparaison AST : 15 fichiers TSX modifiés conservent leurs événements et attributs `href`, `dir`, `disabled`, `value`.

## 15. RTL

Messages arabes et consignes vérifiés sur ordinateur et mobile ; le champ arabe conserve une direction RTL et un focus visible. Test supplémentaire avec direction globale forcée : badges, menus de statut, navigation et tableau produits restent lisibles, sans débordement de page. La position physique existante du bouton de réduction de sidebar n’est pas convertie en mise en page RTL. La direction et les alignements de production ont été conservés.

## 16. Lint

`npm run lint` : réussi, aucune erreur ni avertissement ESLint. L’outil Next signale toujours la dépréciation existante de `next lint`.

## 17. TypeScript

`npm run typecheck` : réussi. `git diff --check` : réussi.

## 18. Build

`npm run build` : réussi, 13 pages statiques générées. Avertissement existant sur les fichiers de verrouillage multiples. Aucun changement de dépendance pour cette intervention.

Résultats détaillés : [validation-summary.json](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/light-color-polish/validation-summary.json).
