# Produits — cartes mobiles V2

## Résultat

À 640 px inclus et en dessous, la liste devient une suite de cartes blanches compactes : miniature de 56 px, nom sur deux lignes, catégorie, prix en MAD et disponibilité/quantité en bas. Un bouton MoreVertical de 44 × 44 px ouvre Modifier et Supprimer. Au-delà de 640 px, le tableau existant est conservé.

Les deux présentations reçoivent la même liste filtrée. Recherche, tri, filtres, pagination, requêtes et handlers de modification/suppression sont partagés. La confirmation de suppression d’origine reste identique. Une quantité absente n’est pas affichée comme zéro ; la condition de disponibilité reste `stockQuantity > 0`. Le handler de modification reçoit seulement une protection contre `null` avant la conversion en texte.

Le menu utilise un portail fixe dans la racine commerce, se positionne à l’intérieur de l’écran et conserve la direction RTL. Il prend en charge le clavier, le clic extérieur, Escape, Tab et le retour au déclencheur. Une correction issue de la QA attend la visibilité effective du portail avant de donner le focus au premier item ; toute attente est annulée à la fermeture.

Les images utilisent contain ; les sources manquantes ou défaillantes affichent le placeholder Package existant. Aucun visuel fictif ni dépendance n’a été ajouté à l’application. La sidebar et les boutons pétrole sont conservés.

## Fichiers

- `app/dashboard/products/page.tsx` : intégration des deux présentations et protection de la quantité absente dans le handler existant.
- `app/dashboard/products/types.ts` : contrat Product partagé, sans changement des champs.
- `app/dashboard/products/components/ProductMobileCards.tsx` : cartes et miniature avec fallback.
- `components/ui/action-menu.tsx` : menu contrôlé accessible et positionnement.
- `app/commerce.css` : styles du menu, tokens et présentation mobile à 640 px inclus.
- `tests/products-recovery.test.cjs` : chargement des nouveaux composants dans le test existant.
- `docs/frontend/DESIGN.md` : conventions des cartes et du menu.

## Validation

Les contrôles demandés sont exécutés par `output/visual-qa/product-cards-v2/verify.cjs`, avec interceptions des API et EventSource. Toutes les modifications/suppressions utilisées dans les tests restent dans les données de démonstration.

- Largeurs : 320, 360, 375, 390, 430, 640, 641, 768 et 1440 px.
- Ouverture/fermeture, première/dernière carte, bords d’écran, cibles de 44 px, badge en bas, noms longs et absence de débordement.
- Clavier : focus initial, flèches, Home/End, Enter, Tab, Escape et retour au déclencheur du dialogue.
- Ciblage correct après recherche, filtre, tri et changement de page.
- Suppression : confirmation annulée sans requête, confirmation acceptée sur le bon identifiant et liste actualisée.
- Quantités nulles, null/0/positif, absence d’image, image chargée et fallback après erreur.
- Chargement, liste vide, erreur puis reprise, noms arabes et menu RTL.
- Tableau desktop : HTML et capture complète identiques à la référence, octet par octet.
- `npm run lint`, `npm run typecheck`, `npm run build` (construction de production Docker) et `git diff --check` réussis.
- Cinq tests existants de récupération du catalogue et de realtime réussis. La dépendance de test temporaire reste hors du projet ; aucun package/lockfile modifié pour ce travail.

Les 11 blocs de requêtes, calculs, filtrage, actions et tableau comparés à la source avant modification sont identiques (`preservation.json`). Les captures avant/après, états et rapports se trouvent dans `output/visual-qa/product-cards-v2/`. Les captures de la version finale servie sur localhost:3000 et le rapport complet se trouvent dans `deployed/`.

La validation complète finale de localhost:3000 est réussie : 43 preuves enregistrées, 22 contrôles réussis, zéro erreur runtime ou de contraste. Les neuf largeurs passent et les fichiers HTML/PNG du tableau desktop restent identiques à la référence.

Les noms sont volontairement limités à deux lignes, avec texte complet dans le nom accessible de la carte et des actions, le titre et la fiche de modification. Les constats de lint sur cette limite, sur le séparateur décoratif existant du fil d’Ariane ou le défilement vertical normal sont acceptés ; aucune erreur de contraste n’est acceptée.
